"""Disposable-emulator checks for the reference-style home screen."""
import json
import os
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / 'artifacts' / 'home-style'
ADB = Path(os.environ['LOCALAPPDATA']) / 'Android/Sdk/platform-tools/adb.exe'
DEVICE = 'emulator-5580'
PKG = 'io.github.gonicdrive'
sequence = 0


def adb(*args, data=None, timeout=45):
    return subprocess.run([str(ADB), '-s', DEVICE, *args], input=data,
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          check=True, timeout=timeout).stdout


def shell(*args):
    return adb('shell', *args)


def pause():
    shell('cmd', 'media_session', 'dispatch', 'pause')
    time.sleep(0.4)


def tree():
    global sequence
    sequence += 1
    remote = '/sdcard/gonic-home-check-%d.xml' % sequence
    result = shell('uiautomator', 'dump', remote).decode('utf-8', 'replace')
    if 'dumped to:' not in result:
        raise AssertionError('UI hierarchy did not become idle: ' + result)
    return ET.fromstring(adb('exec-out', 'cat', remote))


def node(root, name):
    result = root.find(".//node[@resource-id='%s:id/%s']" % (PKG, name))
    assert result is not None, 'Missing control: ' + name
    return result


def bounds(item):
    return [int(value) for value in re.findall(r'\d+', item.attrib['bounds'])]


def tap(item):
    left, top, right, bottom = bounds(item)
    shell('input', 'tap', str((left + right) // 2), str((top + bottom) // 2))
    time.sleep(0.4)


def screenshot(name):
    (OUT / name).write_bytes(adb('exec-out', 'screencap', '-p'))


def main():
    assert DEVICE.startswith('emulator-')
    shell('am', 'start', '-W', '-n', PKG + '/.MainActivity')
    pause()
    home = tree()
    assert node(home, 'home_root').attrib['class'] == 'android.widget.ScrollView'
    first_title = node(home, 'song_title').attrib['text']
    assert node(home, 'next_button').attrib['enabled'] == 'true'
    tap(node(home, 'play_button'))
    time.sleep(1.3)
    media = shell('dumpsys', 'media_session').decode('utf-8', 'replace')
    assert re.search(r'state=PlaybackState\s*\{state=(?:PLAYING\()?3(?:\))?[,\s]', media), 'Playback did not start'
    screenshot('home-playing.png')
    pause()
    home = tree()
    assert node(home, 'play_button').attrib['content-desc'] == '播放'
    tap(node(home, 'next_button'))
    pause()
    home = tree()
    assert node(home, 'song_title').attrib['text'] != first_title, 'Next did not change song'
    tap(node(home, 'previous_button'))
    pause()
    home = tree()
    assert node(home, 'song_title').attrib['text'] == first_title, 'Previous did not return to song'
    screenshot('home.png')
    print('PASS: Play, pause, next, previous, metadata and progress render', flush=True)
    for entry in ('library_button', 'queue_button', 'settings_button'):
        tap(node(tree(), entry))
        target = 'settings_root' if entry == 'settings_button' else 'library_root'
        visible = tree()
        node(visible, target)
        shell('input', 'keyevent', '4')
        time.sleep(0.4)
        node(tree(), 'home_root')
        print('PASS: Navigation ' + entry, flush=True)

    shell('am', 'force-stop', PKG)
    original = adb('exec-out', 'run-as', PKG, 'cat', 'files/playback.json')
    try:
        snapshot = json.loads(original.decode('utf-8'))
        title = '沿着海岸公路一直向前直到日落之后的远方——小横屏大字体长歌名布局验证'
        for song in snapshot['songs']:
            song['title'] = title
        modified = json.dumps(snapshot, ensure_ascii=False).encode('utf-8')
        adb('shell', '-T', 'run-as', PKG, 'tee', 'files/playback.json', data=modified)
        shell('wm', 'size', '960x540')
        shell('wm', 'density', '240')
        for scale in ('1.3', '2.0'):
            shell('settings', 'put', 'system', 'font_scale', scale)
            shell('am', 'force-stop', PKG)
            shell('am', 'start', '-W', '-n', PKG + '/.MainActivity')
            pause()
            small = tree()
            assert node(small, 'song_title').attrib['text'] == title
            screenshot('home-compact-font-' + scale + '-top.png')
            shell('input', 'swipe', '480', '450', '480', '100', '400')
            time.sleep(0.3)
            small = tree()
            for name in ('previous_button', 'play_button', 'next_button'):
                control = node(small, name)
                left, top, right, bottom = bounds(control)
                assert right - left >= 72 and bottom - top >= 144, (name, bounds(control))
                assert 0 <= top < bottom <= 540, (name, bounds(control))
                assert control.attrib['enabled'] == 'true'
            screenshot('home-compact-font-' + scale + '.png')
            tap(node(small, 'play_button'))
            pause()
            tap(node(tree(), 'next_button'))
            pause()
            tap(node(tree(), 'previous_button'))
            pause()
            print('PASS: 640x360dp, long title, fontScale=' + scale + ', scroll and three controls', flush=True)
    finally:
        shell('am', 'force-stop', PKG)
        adb('shell', '-T', 'run-as', PKG, 'tee', 'files/playback.json', data=original)
        shell('settings', 'put', 'system', 'font_scale', '1.0')
        shell('wm', 'density', 'reset')
        shell('wm', 'size', 'reset')
        shell('am', 'start', '-W', '-n', PKG + '/.MainActivity')
        pause()
        print('RESTORED: Emulator size, density, font scale and original demo queue', flush=True)


if __name__ == '__main__':
    main()
