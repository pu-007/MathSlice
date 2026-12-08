"""Force-stop/restart persistence and focused portrait/landscape/dark UI captures."""
import hashlib
import json
import os
import re
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ARTIFACTS = ROOT / 'artifacts'
ADB = os.environ.get('ADB', '/opt/android-sdk/platform-tools/adb')
PACKAGE = 'app.mathslice.mobile'


def adb(*args):
    result = subprocess.run([ADB, *args], capture_output=True, timeout=30)
    result.check_returncode()
    return result.stdout


def capture(name):
    adb('shell', 'uiautomator', 'dump', '/sdcard/MathSliceTest-window.xml')
    xml = adb('exec-out', 'cat', '/sdcard/MathSliceTest-window.xml')
    tree = ET.fromstring(xml)
    intro = next((node for node in tree.iter('node') if node.attrib.get('text') == '先选图片使用'), None)
    if intro is not None:
        left, top, right, bottom = map(int, re.findall(r'\d+', intro.attrib['bounds']))
        adb('shell', 'input', 'tap', str((left + right) // 2), str((top + bottom) // 2))
        adb('shell', 'uiautomator', 'dump', '/sdcard/MathSliceTest-window.xml')
        xml = adb('exec-out', 'cat', '/sdcard/MathSliceTest-window.xml')
    (ARTIFACTS / f'native-{name}.xml').write_bytes(xml)
    (ARTIFACTS / f'native-{name}.png').write_bytes(adb('exec-out', 'screencap', '-p'))
    root = ET.fromstring(xml)
    labels = [node.attrib.get('text', '') for node in root.iter('node')]
    assert any('MathSlice' in text for text in labels), labels
    assert '导出本页' in labels, labels
    assert not any('尚未保存' in text for text in labels), labels
    return labels


def main():
    ARTIFACTS.mkdir(exist_ok=True)
    if not adb('get-serialno').decode().strip().startswith('emulator-'):
        raise RuntimeError('UI configuration checks are limited to a local emulator')
    before = adb('exec-out', 'run-as', PACKAGE, 'cat', 'files/native-projects/projects.json')
    manifest = json.loads(before)
    assert manifest['pages']
    old_rotate = adb('shell', 'settings', 'get', 'system', 'accelerometer_rotation').decode().strip()
    old_rotation = adb('shell', 'settings', 'get', 'system', 'user_rotation').decode().strip()
    old_scale = adb('shell', 'settings', 'get', 'system', 'font_scale').decode().strip()
    old_night = adb('shell', 'cmd', 'uimode', 'night').decode().strip()
    report = {'pagesBefore': len(manifest['pages']), 'captures': {}}
    try:
        adb('shell', 'settings', 'put', 'system', 'accelerometer_rotation', '0')
        adb('shell', 'settings', 'put', 'system', 'user_rotation', '0')
        adb('shell', 'am', 'force-stop', PACKAGE)
        adb('shell', 'am', 'start', '-W', '-n', f'{PACKAGE}/.MainActivity')
        report['captures']['portrait'] = capture('portrait')
        after = adb('exec-out', 'run-as', PACKAGE, 'cat', 'files/native-projects/projects.json')
        assert before == after, 'Restart modified persisted project data'
        report['manifestSha256'] = hashlib.sha256(after).hexdigest()
        report['forceStopRestore'] = True
        adb('shell', 'settings', 'put', 'system', 'user_rotation', '1')
        report['captures']['landscape'] = capture('landscape')
        adb('shell', 'settings', 'put', 'system', 'user_rotation', '0')
        adb('shell', 'settings', 'put', 'system', 'font_scale', '1.3')
        adb('shell', 'cmd', 'uimode', 'night', 'yes')
        report['captures']['darkLargeText'] = capture('dark-large-text')
    finally:
        for key, value in [('accelerometer_rotation', old_rotate), ('user_rotation', old_rotation), ('font_scale', old_scale)]:
            if value == 'null':
                adb('shell', 'settings', 'delete', 'system', key)
            else:
                adb('shell', 'settings', 'put', 'system', key, value)
        mode = 'yes' if 'yes' in old_night else 'auto' if 'auto' in old_night else 'no'
        adb('shell', 'cmd', 'uimode', 'night', mode)
    (ARTIFACTS / 'native-smoke.json').write_text(json.dumps(report, ensure_ascii=False, indent=2))
    print(json.dumps({'forceStopRestore': True, 'pages': report['pagesBefore'], 'captures': list(report['captures'])}, ensure_ascii=False))


if __name__ == '__main__':
    main()
