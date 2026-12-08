"""Read-only export of v0.1 IndexedDB through its running debug WebView.

Run BEFORE installing the native APK. Does not clear or modify application data.
The resulting .mathslice backup imports through native Settings > Restore.
"""
import asyncio
import base64
import hashlib
import json
import os
import subprocess
import zipfile
from pathlib import Path
from playwright.async_api import async_playwright

ROOT = Path(__file__).resolve().parents[1]
ADB = os.environ.get('ADB', '/opt/android-sdk/platform-tools/adb')


async def main():
    pid = subprocess.check_output([ADB, 'shell', 'pidof', 'app.mathslice.mobile'], text=True).strip()
    subprocess.run([ADB, 'forward', 'tcp:9223', f'localabstract:webview_devtools_remote_{pid}'], check=True)
    target = ROOT / 'artifacts' / 'legacy-backup.mathslice'
    fixtures = ROOT / 'tests' / 'fixtures'
    fixtures.mkdir(parents=True, exist_ok=True)
    async with async_playwright() as p:
        browser = await p.chromium.connect_over_cdp('http://127.0.0.1:9223')
        page = browser.contexts[0].pages[0]
        records = await page.evaluate('''async () => {
            const db = await new Promise((ok,no)=>{const r=indexedDB.open('mathslice');r.onsuccess=()=>ok(r.result);r.onerror=()=>no(r.error)});
            window.__backupDb=db;
            const all=store=>new Promise((ok,no)=>{const r=db.transaction(store).objectStore(store).getAll();r.onsuccess=()=>ok(r.result);r.onerror=()=>no(r.error)});
            return {pages:await all('pages'),trash:await all('trash')};
        }''')
        converted = []
        with zipfile.ZipFile(target, 'w', compression=zipfile.ZIP_STORED) as archive:
            pages = [(v, None) for v in records['pages']] + [(v['record'], v['trashedAt']) for v in records['trash']]
            for record, trashed_at in pages:
                encoded = await page.evaluate('''id=>new Promise((ok,no)=>{
                    const r=window.__backupDb.transaction('assets').objectStore('assets').get(id);
                    r.onerror=()=>no(r.error); r.onsuccess=()=>{const f=new FileReader();f.onload=()=>ok(f.result.split(',')[1]);f.onerror=()=>no(f.error);f.readAsDataURL(r.result.original)};
                })''', record['id'])
                data = base64.b64decode(encoded)
                digest = hashlib.sha256(data).hexdigest()
                source = record.get('source') or {}
                edit = record['edit']
                converted.append({
                    'id': record['id'], 'name': record['name'], 'width': record['width'], 'height': record['height'],
                    'fingerprint': digest, 'createdAt': record['createdAt'], 'revision': record['revision'],
                    'trashedAt': trashed_at, 'sourceUri': source.get('uri'), 'mediaUri': source.get('mediaUri'),
                    'sourceTrashed': source.get('trashed', False), 'exportRevision': -1, 'exports': [],
                    'edit': {'rows': edit['horizontal'], 'cols': edit['vertical'],
                             'excluded': [key.replace('/', ':') for key in edit['excluded']],
                             'crop': edit.get('crop', {'left': 0, 'top': 0, 'right': 1, 'bottom': 1}),
                             'mode': 'GRID', 'boxes': []},
                })
                archive.writestr(f"{record['id']}.source", data)
                if record['name'].startswith('MathSliceTestPerf-current-'):
                    (fixtures / f"benchmark-{record['width']}.jpg").write_bytes(data)
            archive.writestr('manifest.json', json.dumps({'schema': 1, 'pages': converted}, ensure_ascii=False))
        await browser.close()
    print(json.dumps({'backup': str(target), 'pages': len(converted), 'bytes': target.stat().st_size}, ensure_ascii=False))


if __name__ == '__main__':
    asyncio.run(main())
