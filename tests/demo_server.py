"""Local Subsonic fixture for emulator smoke tests; no real server or music needed.
Run with bundled Python: python tests/demo_server.py --port 8799
Server: http://10.0.2.2:8799/gonic ; user: demo ; password: gonic-demo123
Binds loopback only. Never logs authentication queries.
"""
import argparse
import hashlib
import io
import json
import math
import struct
import wave
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

ALBUMS = [("road", "Road Test"), ("dawn", "Dawn Horizon"), ("midnight", "Midnight Skyline")]
ALBUM_NAMES = dict(ALBUMS)
SONGS = [
    ("1", "Open Road", "road"),
    ("2", "Night Drive", "road"),
    ("3", "Homeward", "road"),
    ("4", "First Light", "dawn"),
    ("5", "Morning Miles", "dawn"),
    ("6", "Neon Avenue", "midnight"),
    ("7", "After Hours", "midnight"),
]
with io.BytesIO() as output:
    with wave.open(output, "wb") as audio:
        audio.setnchannels(1)
        audio.setsampwidth(2)
        audio.setframerate(16000)
        second = b"".join(struct.pack("<h", int(500 * math.sin(i * 2 * math.pi * 220 / 16000))) for i in range(16000))
        audio.writeframes(second * 40)
    WAV = output.getvalue()
EVENTS = []


class Handler(BaseHTTPRequestHandler):
    def log_message(self, format, *args):
        pass

    def xml(self, inner="", status="ok"):
        payload = ('<?xml version="1.0" encoding="UTF-8"?><subsonic-response '
                   'xmlns="http://subsonic.org/restapi" status="' + status + '" version="1.16.1">'
                   + inner + '</subsonic-response>').encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/xml; charset=utf-8")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def do_GET(self):
        parsed = urlsplit(self.path)
        if parsed.path == "/__health":
            payload = json.dumps(EVENTS).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
            return
        params = parse_qs(parsed.query, keep_blank_values=True)
        endpoint = parsed.path.rsplit("/", 1)[-1]
        if endpoint.endswith(".view"):
            endpoint = endpoint[:-5]
        event = {"endpoint": endpoint}
        # Explicit allowlist: never retain URLs, search queries, or credentials.
        event_params = {
            "stream": ("id",),
            "getRandomSongs": ("size",),
            "getPlaylist": ("id",),
            "getAlbumList2": ("type", "size", "offset"),
            "getAlbum": ("id",),
            "search3": ("artistCount", "albumCount", "songCount", "songOffset"),
        }
        for key in event_params.get(endpoint, ()):
            if key in params:
                event[key] = params[key][0]
        EVENTS.append(event)
        salt = params.get("s", [""])[0]
        token = hashlib.md5(("gonic-demo123" + salt).encode()).hexdigest()
        if params.get("u", [""])[0] != "demo" or params.get("t", [""])[0] != token:
            self.xml('<error code="40" message="Wrong username or password"/>', "failed")
            return
        if endpoint == "stream":
            event.setdefault("id", "")
            start, end = 0, len(WAV) - 1
            if self.headers.get("Range", "").startswith("bytes="):
                range_start, _, range_end = self.headers["Range"][6:].partition("-")
                start = int(range_start or 0)
                end = min(int(range_end) if range_end else end, end)
            if start >= len(WAV):
                self.send_response(416)
                self.send_header("Content-Range", "bytes */" + str(len(WAV)))
                self.end_headers()
                return
            partial = start > 0 or bool(self.headers.get("Range"))
            self.send_response(206 if partial else 200)
            self.send_header("Content-Type", "audio/wav")
            self.send_header("Accept-Ranges", "bytes")
            if partial:
                self.send_header("Content-Range", f"bytes {start}-{end}/{len(WAV)}")
            self.send_header("Content-Length", str(end - start + 1))
            self.end_headers()
            try:
                self.wfile.write(WAV[start:end + 1])
            except (BrokenPipeError, ConnectionResetError):
                pass
            return
        def song(item, tag="song"):
            return (f'<{tag} id="{item[0]}" title="{item[1]}" artist="Gonic Drive Demo" '
                    f'album="{ALBUM_NAMES[item[2]]}" albumId="{item[2]}" '
                    'duration="40" contentType="audio/wav" suffix="wav" isDir="false"/>')

        def album(item, include_songs=False):
            tracks = [track for track in SONGS if track[2] == item[0]]
            attributes = (f'id="{item[0]}" name="{item[1]}" artist="Gonic Drive Demo" '
                          f'songCount="{len(tracks)}" duration="{40 * len(tracks)}"')
            if include_songs:
                return '<album ' + attributes + '>' + ''.join(song(track) for track in tracks) + '</album>'
            return '<album ' + attributes + '/>'

        def page(items, size_key="size", offset_key="offset", default_size=10):
            size = max(0, int(params.get(size_key, [str(default_size)])[0]))
            offset = max(0, int(params.get(offset_key, ["0"])[0]))
            return items[offset:offset + size]

        try:
            if endpoint == "ping":
                self.xml()
            elif endpoint == "getRandomSongs":
                self.xml("<randomSongs>" + "".join(song(item) for item in SONGS) + "</randomSongs>")
            elif endpoint == "getPlaylists":
                self.xml('<playlists><playlist id="road" name="Road Test" songCount="3" duration="120"/></playlists>')
            elif endpoint == "getPlaylist":
                self.xml('<playlist id="road" name="Road Test" songCount="3">'
                         + "".join(song(item, "entry") for item in SONGS[:3]) + "</playlist>")
            elif endpoint == "getAlbumList2":
                albums = page(sorted(ALBUMS, key=lambda item: item[1].casefold()))
                self.xml("<albumList2>" + "".join(album(item) for item in albums) + "</albumList2>")
            elif endpoint == "getAlbum":
                item = next((item for item in ALBUMS if item[0] == params.get("id", [""])[0]), None)
                if item is None:
                    self.xml('<error code="70" message="Album not found"/>', "failed")
                else:
                    self.xml(album(item, include_songs=True))
            elif endpoint == "search3":
                if "query" not in params:
                    self.xml('<error code="10" message="Missing query parameter"/>', "failed")
                    return
                query = params["query"][0].casefold()
                # Gonic uses a literal pair of quotes as its all-songs marker.
                matches = [item for item in SONGS if query in ('', '""') or query in item[1].casefold()]
                tracks = page(matches, "songCount", "songOffset", 20)
                self.xml("<searchResult3>" + "".join(song(item) for item in tracks) + "</searchResult3>")
            else:
                self.xml('<error code="70" message="Not found"/>', "failed")
        except ValueError:
            self.xml('<error code="10" message="Invalid pagination parameter"/>', "failed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=8799)
    parser.add_argument("--extra-songs", type=int, default=0,
                        help="Add N Road Test tracks for pagination tests (default: 0)")
    options = parser.parse_args()
    if options.extra_songs < 0:
        parser.error("--extra-songs must be non-negative")
    SONGS.extend((str(8 + index), f"Pagination Track {index + 1:03d}", "road")
                 for index in range(options.extra_songs))
    print(f"Local Subsonic fixture listening on 127.0.0.1:{options.port}", flush=True)
    ThreadingHTTPServer(("127.0.0.1", options.port), Handler).serve_forever()
