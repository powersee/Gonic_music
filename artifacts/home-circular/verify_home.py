"""Verify the circular home screen on a prepared, disposable Android emulator.

Based on artifacts/home-style/verify_home.py. Run manually only after installing
an appropriate debug APK and preparing a working demo connection/queue (at least
2 songs) and its demo server/adb reverse separately. This script does not build,
install, configure connections, start servers, or change port forwards.

GONIC_TEST_DEVICE selects the emulator (default: emulator-5580). Physical devices
are rejected before any adb command, with a second ro.kernel.qemu check before
mutations. A dedicated emulator is required: display overrides, font scale and
queue metadata are temporarily changed. All original values/queue bytes are
restored in finally, leaving the app stopped so it cannot rewrite that snapshot.
Only home screenshots are saved. Queue bytes, session dumps and UI XML stay in
memory; temporary device XML is removed, including for settings navigation.

The numeric footer validator also enforces 0/0 when it observes an empty queue.
This script uses the existing demo queue and does not create an empty-state test
or edit connection secrets. Emulator shutdown prevents finally from restoring
remote state; use only a disposable emulator and review the reported outcome.
"""
import json
import os
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / 'artifacts' / 'home-circular'
ADB = Path(os.environ.get('LOCALAPPDATA', '')) / 'Android/Sdk/platform-tools/adb.exe'
DEVICE = os.environ.get('GONIC_TEST_DEVICE', 'emulator-5580').strip()
PKG = 'io.github.gonicdrive'
BUTTONS = ('previous_button', 'play_button', 'next_button')
QUEUE_FILES = ('files/playback.json', 'files/playback.json.bak', 'files/playback.json.new')
LONG_TITLE = '沿着海岸公路一直向前直到日落之后的远方——小横屏大字体长歌名布局验证'
sequence = 0


def require(condition, message):
    # Do not let python -O remove device restrictions or verification checks.
    if not condition:
        raise AssertionError(message)


def adb(*args, data=None, timeout=45):
    require(DEVICE.startswith('emulator-') and re.fullmatch(r'emulator-[0-9]+', DEVICE),
            'Use GONIC_TEST_DEVICE=emulator-<port> on a disposable emulator only')
    return subprocess.run([str(ADB), '-s', DEVICE, *args], input=data,
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          check=True, timeout=timeout).stdout


def shell(*args):
    return adb('shell', *args)


def emulator_only():
    # adb() validates the serial before this first read-only command as well.
    require(adb('get-state').strip() == b'device', 'Selected emulator is not ready')
    require(shell('getprop', 'ro.kernel.qemu').strip() == b'1',
            'Selected serial is not an Android emulator; refusing all changes')


def pause():
    # Keep UIAutomator dumps idle and screenshots quiet, as in the original check.
    shell('cmd', 'media_session', 'dispatch', 'pause')
    time.sleep(0.4)


def force_stop():
    shell('am', 'force-stop', PKG)


def start_home():
    shell('am', 'start', '-W', '-n', PKG + '/.MainActivity')
    pause()


def tree():
    global sequence
    sequence += 1
    remote = '/sdcard/gonic-home-circular-%d-%d.xml' % (os.getpid(), sequence)
    try:
        # Decorative progress can be omitted; check_progress also inspects layout XML.
        result = shell('uiautomator', 'dump', remote).decode('utf-8', 'replace')
        require('dumped to:' in result, 'UI hierarchy did not become idle')
        return ET.fromstring(adb('exec-out', 'cat', remote))
    finally:
        # Never keep settings/account fields in a persistent UI artifact.
        shell('rm', '-f', remote)


def find(root, name):
    return root.find(".//node[@resource-id='%s:id/%s']" % (PKG, name))


def node(root, name):
    result = find(root, name)
    require(result is not None, 'Missing control: ' + name)
    return result


def bounds(item):
    match = re.fullmatch(r'\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]',
                         item.attrib.get('bounds', ''))
    require(match is not None, 'Invalid native view bounds')
    return tuple(int(value) for value in match.groups())


def tap(item):
    require(item.attrib.get('enabled') == 'true', 'Cannot tap a disabled control')
    left, top, right, bottom = bounds(item)
    require(left < right and top < bottom, 'Cannot tap an invisible control')
    shell('input', 'tap', str((left + right) // 2), str((top + bottom) // 2))
    time.sleep(0.3)


def screenshot(name):
    home = tree()
    node(home, 'home_root')
    require(find(home, 'settings_root') is None, 'Only home screenshots are allowed')
    (OUT / name).write_bytes(adb('exec-out', 'screencap', '-p'))


def wait_for_id(name, text=None, timeout=20):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        root = tree()
        control = find(root, name)
        if control is not None and (text is None or control.attrib.get('text') == text):
            return root
        time.sleep(0.25)
    raise AssertionError('Timed out waiting for control/metadata: ' + name)


def footer(root, expected=None):
    value = node(root, 'home_footer').attrib.get('text', '')
    match = re.fullmatch(r'([0-9]+)/([0-9]+)', value)
    require(match is not None, 'Footer must contain only digits/digits')
    current, total = (int(part) for part in match.groups())
    require((total == 0 and current == 0) or (total > 0 and 1 <= current <= total),
            'Footer index is outside the queue; an empty queue must display 0/0')
    if expected is not None:
        require((current, total) == expected, 'Footer does not match the loaded queue/index')
    return current, total


def wait_for_queue(expected, title=None, timeout=25):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        root = tree()
        if find(root, 'home_footer') is not None:
            actual = footer(root)
            ready = all(find(root, name) is not None
                        and node(root, name).attrib.get('enabled') == 'true'
                        for name in BUTTONS)
            title_matches = title is None or node(root, 'song_title').attrib.get('text') == title
            if actual == expected and ready and title_matches:
                return root
        time.sleep(0.25)
    raise AssertionError('Prepared demo queue/index/metadata did not become ready')


def session():
    # Read only our package's session; never print/persist dumpsys metadata or URLs.
    lines = shell('dumpsys', 'media_session').decode('utf-8', 'replace').splitlines()
    matches = []
    for index, line in enumerate(lines):
        if line.strip() != 'package=' + PKG:
            continue
        indent = len(line) - len(line.lstrip())
        block = []
        for following in lines[index + 1:]:
            if following.strip() and len(following) - len(following.lstrip()) < indent:
                break
            block.append(following)
        text = '\n'.join(block)
        state = re.search(r'state=PlaybackState\s*\{state=(?:[A-Z_]+\()?([0-9]+)(?:\))?[,\s]', text)
        queue = re.search(r'(?m)^\s*queueTitle=.*\bsize=([0-9]+)', text)
        if state is not None:
            matches.append((int(state.group(1)), int(queue.group(1)) if queue else None))
    require(len(matches) == 1, 'Expected exactly one media session belonging to the app')
    return matches[0]


def wait_for_playback(playing, queue_size, timeout=25):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        state, size = session()
        # Android's legacy queue is published by Media3; compare it when available.
        require(size is None or size == queue_size, 'Session queue size differs from the test snapshot')
        if state == (3 if playing else 2):
            root = tree()
            label = node(root, 'play_button').attrib.get('content-desc', '')
            status = node(root, 'status').attrib.get('text', '')
            if playing and label == '暂停' and status == '正在播放':
                return root
            if not playing and label == '播放' and status in ('已暂停', '准备好了 · 随时出发'):
                return root
        # BUFFERING (6), rendering and network preparation can take time.
        time.sleep(0.3)
    raise AssertionError('Playback state, accessible action and visible status did not converge')


def check_progress(root):
    require(node(root, 'home_root').attrib.get('class') == 'android.widget.ScrollView',
            'Home must retain its scroll container')
    layout = ET.parse(ROOT / 'app/src/main/res/layout/activity_main.xml').getroot()
    android_id = '{http://schemas.android.com/apk/res/android}id'
    source_bars = [item for item in layout.iter() if item.tag in ('ProgressBar', 'SeekBar')]
    require(len(source_bars) == 1 and source_bars[0].get(android_id) == '@+id/song_progress',
            'Native layout must contain only the upper song_progress')
    require(not any(item.get(android_id) == '@+id/footer_progress' for item in layout.iter()),
            'Duplicate footer_progress remains in the native layout')
    require(find(root, 'footer_progress') is None, 'Duplicate footer_progress remains')
    # Decorative progress is excluded from accessibility; verify its source above.
    bars = [item for item in root.iter('node')
            if item.attrib.get('class') in ('android.widget.ProgressBar', 'android.widget.SeekBar')]
    require(len(bars) <= 1 and all(item.attrib.get('resource-id') == PKG + ':id/song_progress'
                                  for item in bars), 'Home has an unexpected extra progress control')
    footer(root)


def check_circles(root, width, height, density):
    viewport = bounds(node(root, 'home_root'))
    measured = []
    for name in BUTTONS:
        control = node(root, name)
        left, top, right, bottom = bounds(control)
        w, h = right - left, bottom - top
        require(abs(w - h) <= 1, name + ': native bounds are not square within 1px')
        require(w * 160 >= 48 * density and h * 160 >= 48 * density,
                name + ': native touch target is smaller than 48dp')
        require(0 <= left < right <= width and 0 <= top < bottom <= height,
                name + ': control is outside the display')
        require(viewport[0] <= left and right <= viewport[2]
                and viewport[1] <= top and bottom <= viewport[3],
                name + ': control is clipped by the home viewport')
        require(control.attrib.get('class') == 'android.widget.Button'
                and control.attrib.get('enabled') == 'true'
                and control.attrib.get('clickable') == 'true'
                and control.attrib.get('focusable') == 'true',
                name + ': missing accessible, enabled native button semantics')
        measured.append((left, top, right, bottom))
    previous, play, following = measured
    diameters = [right - left for left, top, right, bottom in measured]
    require(abs(diameters[0] - diameters[2]) <= 1, 'Side buttons have different diameters')
    require(diameters[1] > max(diameters[0], diameters[2]), 'Primary button must be larger')
    for before, after in ((previous, play), (play, following)):
        require((after[0] - before[2]) * 160 >= 8 * density,
                'Adjacent native button bounds are closer than 8dp')
        require(abs((before[1] + before[3]) - (after[1] + after[3])) <= 2,
                'Circular buttons are not vertically centered')
    # Checking native bounds is conservative: drawn circles sit inside these views.
    require(node(root, 'previous_button').attrib.get('content-desc') == '上一曲',
            'Previous button has the wrong accessible action')
    require(node(root, 'next_button').attrib.get('content-desc') == '下一曲',
            'Next button has the wrong accessible action')


def scroll_to_bottom(density):
    previous = None
    stable = 0
    for attempt in range(16):
        root = tree()
        signature = tuple((item.attrib.get('resource-id'), item.attrib.get('bounds'))
                          for item in node(root, 'home_root').iter('node'))
        stable = stable + 1 if signature == previous else 0
        if stable >= 2:
            return root
        previous = signature
        left, top, right, bottom = bounds(node(root, 'home_root'))
        inset = max(8, round(24 * density / 160))
        require(bottom - top > inset * 2, 'Home viewport is too small for a safe swipe')
        x = str((left + right) // 2)
        shell('input', 'swipe', x, str(bottom - inset), x, str(top + inset), '400')
        time.sleep(0.3)
    raise AssertionError('Home did not reach a stable scroll bottom')


def display_value(kind):
    output = shell('wm', kind).decode('utf-8', 'replace')
    pattern = r'([0-9]+x[0-9]+)' if kind == 'size' else r'([0-9]+)'
    physical = re.search(r'(?m)^Physical ' + kind + r':\s*' + pattern + r'\s*$', output)
    override = re.search(r'(?m)^Override ' + kind + r':\s*' + pattern + r'\s*$', output)
    require(physical is not None, 'Cannot read the emulator original ' + kind)
    return physical.group(1), override.group(1) if override else None


def check_display(width, height, density):
    physical_size, override_size = display_value('size')
    physical_density, override_density = display_value('density')
    require((override_size or physical_size) == '%dx%d' % (width, height),
            'Emulator did not apply the requested display size')
    require(int(override_density or physical_density) == density,
            'Emulator did not apply the requested density')


def backup_queue():
    original = {}
    for path in QUEUE_FILES:
        try:
            shell('run-as', PKG, 'ls', path)
        except subprocess.CalledProcessError as error:
            # Missing AtomicFile companions are normal; other run-as errors are not.
            require(b'No such file or directory' in error.stderr + error.stdout,
                    'Cannot inspect original app queue files')
            original[path] = None
        else:
            original[path] = adb('exec-out', 'run-as', PKG, 'cat', path)
    require(original[QUEUE_FILES[0]] is not None, 'Prepare a persisted demo queue before running this script')
    return original


def fixture(original):
    try:
        snapshot = json.loads(original[QUEUE_FILES[0]].decode('utf-8'))
    except (ValueError, UnicodeError):
        raise AssertionError('Prepared playback snapshot is not valid UTF-8 JSON') from None
    require(isinstance(snapshot, dict) and isinstance(snapshot.get('songs'), list),
            'Prepared playback snapshot does not contain a song queue')
    require(set(snapshot) <= {'owner', 'songs', 'index', 'position'},
            'Unexpected playback fields; refusing to copy potentially sensitive data')
    require(isinstance(snapshot.get('owner'), str) and snapshot['owner'], 'Queue owner is missing')
    require(len(snapshot['songs']) >= 2, 'Prepare at least two demo songs for next/previous checks')
    for song in snapshot['songs']:
        require(isinstance(song, dict) and set(song) <= {'id', 'title', 'artist', 'album', 'duration'},
                'Unexpected song fields; only non-sensitive queue metadata is allowed')
        require(isinstance(song.get('id'), str) and isinstance(song.get('title'), str)
                and song['id'] and song['title'], 'Demo songs need IDs and visible titles')
    # Start away from an end-of-song boundary; preserve every real song ID/owner.
    snapshot['index'] = 1 if len(snapshot['songs']) > 2 else 0
    snapshot['position'] = 0
    return snapshot


def write_fixture(snapshot):
    force_stop()
    # AtomicFile must not resurrect a backup from a different fixture.
    shell('run-as', PKG, 'rm', '-f', *QUEUE_FILES[1:])
    payload = json.dumps(snapshot, ensure_ascii=False).encode('utf-8')
    adb('shell', '-T', 'run-as', PKG, 'tee', QUEUE_FILES[0], data=payload)


def restore(original_size, original_density, original_font, original_queue, display_changed):
    failures = []

    def attempt(label, operation):
        try:
            operation()
        except BaseException:
            # Continue all cleanup steps, without logging subprocess/UI/queue data.
            failures.append(label)

    attempt('stop app', force_stop)
    if display_changed:
        attempt('size', lambda: shell('wm', 'size', original_size[1] or 'reset'))
        attempt('density', lambda: shell('wm', 'density', original_density[1] or 'reset'))
        if original_font == 'null':
            attempt('font scale', lambda: shell('settings', 'delete', 'system', 'font_scale'))
        else:
            attempt('font scale', lambda: shell('settings', 'put', 'system', 'font_scale', original_font))
    if original_queue is not None:
        for path, contents in original_queue.items():
            if contents is None:
                attempt('absent queue file', lambda path=path: shell('run-as', PKG, 'rm', '-f', path))
            else:
                attempt('queue file', lambda path=path, contents=contents:
                        adb('shell', '-T', 'run-as', PKG, 'tee', path, data=contents))

        def verify_queue():
            require(backup_queue() == original_queue, 'Original queue bytes were not restored')

        attempt('queue byte verification', verify_queue)
    if display_changed:
        attempt('size verification', lambda: require(display_value('size') == original_size,
                                                    'Original display size was not restored'))
        attempt('density verification', lambda: require(display_value('density') == original_density,
                                                       'Original density was not restored'))
        attempt('font verification', lambda: require(
            shell('settings', 'get', 'system', 'font_scale').decode('utf-8').strip() == original_font,
            'Original font scale was not restored'))
    require(not failures, 'RESTORE FAILED: ' + ', '.join(failures))
    print('RESTORED: Original size, density, font_scale and exact queue bytes; app stopped', flush=True)


def main():
    emulator_only()
    original_size = display_value('size')
    original_density = display_value('density')
    original_font = shell('settings', 'get', 'system', 'font_scale').decode('utf-8').strip()
    require(original_font == 'null' or re.fullmatch(r'[0-9]+(?:\.[0-9]+)?', original_font),
            'Cannot safely preserve the original font_scale')
    original_queue = None
    display_changed = False
    try:
        force_stop()
        original_queue = backup_queue()
        snapshot = fixture(original_queue)
        OUT.mkdir(parents=True, exist_ok=True)
        display_changed = True  # Set before the first command so partial failure restores too.
        shell('wm', 'size', '1920x1080')
        shell('wm', 'density', '160')
        shell('settings', 'put', 'system', 'font_scale', '1.0')
        check_display(1920, 1080, 160)
        write_fixture(snapshot)
        start_home()
        count = len(snapshot['songs'])
        index = snapshot['index']
        expected = (index + 1, count)
        home = wait_for_queue(expected, snapshot['songs'][index]['title'])
        check_progress(home)
        check_circles(home, 1920, 1080, 160)
        require(node(home, 'play_button').attrib.get('content-desc') == '播放',
                'Initially paused player must expose the play action')
        screenshot('home.png')

        tap(node(home, 'play_button'))
        playing = wait_for_playback(True, count)
        footer(playing, expected)
        screenshot('home-playing.png')
        # Exercise the actual pause button; the global pause remains a safety net.
        tap(node(tree(), 'play_button'))
        home = wait_for_playback(False, count)
        footer(home, expected)
        pause()
        next_index = (index + 1) % count
        tap(node(home, 'next_button'))
        pause()
        home = wait_for_queue((next_index + 1, count), snapshot['songs'][next_index]['title'])
        tap(node(home, 'previous_button'))
        pause()
        home = wait_for_queue(expected, snapshot['songs'][index]['title'])
        check_progress(home)
        screenshot('home-after-transport.png')
        print('PASS: One progress bar, numeric queue footer, square circular targets, play/pause and next/previous', flush=True)

        for entry in ('library_button', 'queue_button', 'settings_button'):
            tap(node(home, entry))
            wait_for_id('settings_root' if entry == 'settings_button' else 'library_root')
            shell('input', 'keyevent', '4')
            home = wait_for_queue(expected, snapshot['songs'][index]['title'])
            print('PASS: Navigation and Back for ' + entry, flush=True)

        for song in snapshot['songs']:
            song['title'] = LONG_TITLE
        for scale in ('1.3', '2.0'):
            force_stop()
            shell('wm', 'size', '960x540')
            shell('wm', 'density', '240')
            shell('settings', 'put', 'system', 'font_scale', scale)
            check_display(960, 540, 240)
            write_fixture(snapshot)
            start_home()
            small = wait_for_id('song_title', text=LONG_TITLE)
            screenshot('home-compact-font-' + scale + '-top.png')
            small = scroll_to_bottom(240)
            check_circles(small, 960, 540, 240)
            footer(small, expected)
            require(node(small, 'play_button').attrib.get('content-desc') == '播放',
                    'Compact player must remain paused')
            require(find(small, 'footer_progress') is None, 'Duplicate footer progress remains')
            screenshot('home-compact-font-' + scale + '.png')
            print('PASS: 640x360dp, long title, fontScale=' + scale
                  + ', scroll bottom, square targets >=48dp and gaps >=8dp', flush=True)
    finally:
        restore(original_size, original_density, original_font, original_queue, display_changed)


if __name__ == '__main__':
    main()
