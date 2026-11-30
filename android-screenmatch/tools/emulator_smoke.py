"""Two real MediaProjection capture cycles on the project's 1080x2400 emulator.

Installs the debug APK, grants test permissions, clears emulator logcat and
captures the launcher. Refuses physical-device serials. No browser/network used.
"""
import argparse
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

p = argparse.ArgumentParser()
p.add_argument('--adb', required=True)
p.add_argument('--serial', required=True)
p.add_argument('--output-dir', type=Path)
args = p.parse_args()
assert args.serial.startswith('emulator-'), 'Use a disposable emulator, not a phone.'
root = Path(__file__).resolve().parents[1]
out = args.output_dir or root / 'validation'
out.mkdir(parents=True, exist_ok=True)


def adb(*command, binary=False):
    return subprocess.check_output([args.adb, '-s', args.serial, *command], text=not binary,
                                   timeout=90 if command[0] == 'install' else 15)


def nodes():
    adb('shell', 'uiautomator', 'dump', '/sdcard/screenmatch-smoke.xml')
    return ET.fromstring(adb('shell', 'cat', '/sdcard/screenmatch-smoke.xml'))


def click_node(predicate):
    for n in nodes().iter('node'):
        if predicate(n):
            x1, y1, x2, y2 = map(int, re.findall(r'\d+', n.get('bounds')))
            if x2 > x1 and y2 > y1:
                adb('shell', 'input', 'tap', str((x1+x2)//2), str((y1+y2)//2))
                return True
    return False


def wait_for(predicate, seconds=30):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(.25)
    raise AssertionError('Timed out waiting for capture state')


def overlay_windows():
    # Legacy `uiautomator dump` omits non-focused overlay roots. WindowManager
    # exposes their actual laid-out bounds; match our manual button's gravity.
    return [block for block in adb('shell', 'dumpsys', 'window', 'windows').split('  Window #')
            if 'package=kr.screenmatch.lab appop=SYSTEM_ALERT_WINDOW' in block and 'isVisible=true' in block]


def click_capture_overlay():
    for block in overlay_windows():
        if 'gr=TOP END CENTER' not in block:
            continue
        bounds = re.search(r' frame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]', block)
        if bounds:
            left, top, right, bottom = map(int, bounds.groups())
            # First child is the action, the last child is the close button.
            adb('shell', 'input', 'tap', str(round(left + (right-left)*.4)), str((top+bottom)//2))
            return True
    return False


def begin_capture(cycle):
    if len(re.findall(r'\bCAPTURING searchMs=', adb('logcat', '-d', '-s', 'ScreenMatch:I', '*:S'))) >= cycle:
        return True
    click_capture_overlay()
    return False


def open_result():
    if 'kr.screenmatch.lab/.MainActivity' in adb('shell', 'dumpsys', 'activity', 'activities').split('topResumedActivity=')[-1].splitlines()[0]:
        return True
    click_capture_overlay()
    return False


assert '1080x2400' in adb('shell', 'wm', 'size'), 'This smoke fixture expects Pixel 6 resolution.'
adb('install', '-r', str(root / 'app/build/outputs/apk/debug/app-debug.apk'))
adb('shell', 'pm', 'grant', 'kr.screenmatch.lab', 'android.permission.POST_NOTIFICATIONS')
adb('shell', 'appops', 'set', 'kr.screenmatch.lab', 'SYSTEM_ALERT_WINDOW', 'allow')
adb('shell', 'svc', 'wifi', 'disable')
adb('shell', 'svc', 'data', 'disable')
adb('logcat', '-c')
adb('shell', 'am', 'start', '-n', 'kr.screenmatch.lab/.MainActivity')

for cycle in (1, 2):
    for attempt in range(5):
        if click_node(lambda n: n.get('text') == '현재 화면 검사 준비'):
            break
        adb('shell', 'input', 'swipe', '500', '500', '500', '2100', '450')
    else:
        raise AssertionError('Prepare button missing')
    assert click_node(lambda n: n.get('resource-id') == 'android:id/button1'), 'System capture consent missing'
    wait_for(lambda: 'CaptureService' in adb('shell', 'dumpsys', 'activity', 'services', 'kr.screenmatch.lab'))
    adb('shell', 'input', 'keyevent', 'KEYCODE_HOME')
    # Find the live overlay rather than relying on a particular window position.
    wait_for(lambda: 'com.google.android.apps.nexuslauncher' in adb('shell', 'dumpsys', 'activity', 'activities').split('topResumedActivity=')[-1].splitlines()[0])
    wait_for(lambda: begin_capture(cycle))
    wait_for(lambda: len(re.findall(r'\bDONE searchMs=', adb('logcat', '-d', '-s', 'ScreenMatch:I', '*:S'))) >= cycle, 60)
    # DONE is published before result UI/notification delivery has finished.
    # Let the four-second result bubble finish before opening the manual result.
    time.sleep(.6)
    wait_for(lambda: not any('gr=TOP CENTER ' in w for w in overlay_windows()))
    wait_for(open_result)
    tree = nodes()
    text = '\n'.join(n.get('text', '') for n in tree.iter('node'))
    assert '판단 보류' in text, text
    ET.ElementTree(tree).write(out / f'cycle-{cycle}.xml', encoding='utf-8')
    (out / f'cycle-{cycle}.png').write_bytes(adb('exec-out', 'screencap', '-p', binary=True))
    wait_for(lambda: 'CaptureService' not in adb('shell', 'dumpsys', 'activity', 'services', 'kr.screenmatch.lab'))
    print(f'Capture cycle {cycle}: capture -> search -> OCR -> result; service stopped', flush=True)

log = adb('logcat', '-d', '-s', 'ScreenMatch:I', '*:S')
(out / 'capture-stages.log').write_text(log)
phases = re.findall(r'\b(ARMED|CAPTURING|SEARCH|OCR|DONE|ERROR) searchMs=', log)
assert 'ERROR' not in phases, log
for stage in ('CAPTURING', 'SEARCH', 'OCR', 'DONE'):
    assert phases.count(stage) == 2, (stage, phases)
assert phases.index('SEARCH') < phases.index('OCR') < phases.index('DONE'), phases
print('PASS: two sequential offline capture cycles', flush=True)
