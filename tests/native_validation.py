"""Run native instrumentation on a local emulator and collect JSON evidence.

Build APKs first. Optional MATHSLICE_MODEL points to the official pinned ONNX file;
otherwise the model test downloads it. Existing application data is never cleared.
"""
import hashlib
import json
import os
import re
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ARTIFACTS = ROOT / 'artifacts'
ADB = os.environ.get('ADB', '/opt/android-sdk/platform-tools/adb')
PACKAGE = 'app.mathslice.mobile'
HASH = 'eb13b44b25bb36f89528b68720af8a61d9cf381176107f465db1757b65d086e1'


def adb(*args, timeout=60):
    result = subprocess.run([ADB, *map(str, args)], capture_output=True, timeout=timeout)
    if result.returncode:
        raise RuntimeError(result.stderr.decode(errors='replace'))
    return result.stdout


def seed(path, name):
    device = f'/data/local/tmp/MathSliceTest-{name}'
    adb('push', path, device)
    adb('shell', 'run-as', PACKAGE, 'cp', device, f'files/native-validation-{name}')


def main():
    ARTIFACTS.mkdir(exist_ok=True)
    serial = adb('get-serialno').decode().strip()
    if not serial.startswith('emulator-'):
        raise RuntimeError('This suite is scoped to a local emulator; it does not clear data.')
    adb('install', '-r', ROOT / 'android/app/build/outputs/apk/debug/app-debug.apk', timeout=120)
    adb('install', '-r', ROOT / 'android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk', timeout=120)
    if model := os.environ.get('MATHSLICE_MODEL'):
        path = Path(model)
        with path.open('rb') as stream:
            digest = hashlib.file_digest(stream, 'sha256').hexdigest()
        if digest != HASH:
            raise RuntimeError('Model SHA-256 does not match official pinned model')
        seed(path, 'model.onnx')
    backup = ARTIFACTS / 'legacy-backup.mathslice'
    if backup.exists():
        seed(backup, 'legacy.mathslice')
    output = adb('shell', 'am', 'instrument', '-w', '-e', 'class',
                 'app.mathslice.mobile.NativePipelineTest,app.mathslice.mobile.ComposeEditorTest',
                 f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner', timeout=600).decode()
    (ARTIFACTS / 'native-instrumentation.txt').write_text(output)
    print(output)
    if not re.search(r'OK \(\d+ tests?\)', output) or 'FAILURES!!!' in output:
        raise RuntimeError('Native instrumentation failed; see artifacts/native-instrumentation.txt')
    for name in ['performance', 'ui-performance', 'ocr', 'exif', 'png-pixels', 'migration', 'model-download']:
        try:
            result = adb('exec-out', 'run-as', PACKAGE, 'cat', f'files/native-validation/{name}.json')
        except RuntimeError:
            if name in {'migration', 'model-download'}:
                continue
            raise
        (ARTIFACTS / f'native-{name}.json').write_bytes(result)
    baseline = ARTIFACTS / 'android-performance-current.json'
    if not baseline.exists():
        baseline = ROOT / 'docs/evidence/android-performance-v0.1.0.json'
    if baseline.exists():
        old = json.loads(baseline.read_text())
        current = json.loads((ARTIFACTS / 'native-performance.json').read_text())
        ui = json.loads((ARTIFACTS / 'native-ui-performance.json').read_text())
        comparisons = []
        for case in current['cases']:
            previous = next(v for v in old['cases'] if v['source'] == case['source'])
            assert previous['sourceBytes'] == case['sourceBytes']
            fixture = ROOT / 'tests' / 'fixtures' / f'benchmark-{case["source"][0]}.jpg'
            with fixture.open('rb') as stream:
                assert hashlib.file_digest(stream, 'sha256').hexdigest() == case['sourceSha256']
            comparisons.append({'source': case['source'], 'oldSeconds': previous['totalSeconds'],
                                'nativeMedianSeconds': case['medianSeconds'],
                                'nativeSpeedup': previous['totalSeconds'] / case['medianSeconds'],
                                'fullUiMedianSeconds': next(c for c in ui['cases'] if c['source'] == case['source'])['medianSeconds'],
                                'fullUiSpeedup': previous['totalSeconds'] / next(c for c in ui['cases'] if c['source'] == case['source'])['medianSeconds']})
        (ARTIFACTS / 'native-comparison.json').write_text(json.dumps({'device': serial, 'cases': comparisons}, indent=2))
        print(json.dumps(comparisons, indent=2))


if __name__ == '__main__':
    main()
