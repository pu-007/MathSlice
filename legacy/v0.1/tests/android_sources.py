"""Real native picker, optional permission UI, automatic system trash and restore.
Runs only on a local emulator. Uses synthetic MathSliceTestSource files.
"""
import asyncio
import json
import re
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from playwright.async_api import async_playwright, expect
from android import ADB, PACKAGE, adb, connect, native
from browser import ARTIFACTS, png, settled


def ui():
    adb('shell','uiautomator','dump','/sdcard/MathSliceTestUI.xml')
    return ET.fromstring(adb('shell','cat','/sdcard/MathSliceTestUI.xml').decode())


def tap_node(root,predicate):
    parents={child:parent for parent in root.iter() for child in parent}
    for node in root.iter('node'):
        if predicate(node):
            while node.get('clickable')!='true' and node in parents and not node.get('content-desc','').startswith('MathSliceTestSource'):
                node=parents[node]
            bounds=re.findall(r'\d+',node.get('bounds',''))
            if len(bounds)!=4:continue
            a,b,c,d=map(int,bounds)
            adb('shell','input','tap',str((a+c)//2),str((b+d)//2))
            return True
    return False


async def main():
    serial=adb('get-serialno').decode().strip()
    if not serial.startswith('emulator-'):raise RuntimeError('This test only runs on an emulator')
    ARTIFACTS.mkdir(exist_ok=True)
    name=f'MathSliceTestSource-{int(time.time())}.png'
    path=ARTIFACTS/name;path.write_bytes(png(1000,1600)+name.encode())
    remote=f'/sdcard/Pictures/{name}'
    adb('push',str(path),remote)
    adb('shell','am','broadcast','-a','android.intent.action.MEDIA_SCANNER_SCAN_FILE','-d',f'file://{remote}')
    connect()
    report={'device':serial}
    async with async_playwright() as p:
        browser=await p.chromium.connect_over_cdp('http://127.0.0.1:9223')
        page=browser.contexts[0].pages[0];await settled(page)
        if await page.locator('#dialog-close').count():await page.locator('#dialog-close').click()
        await page.locator('#import').click()
        root=await asyncio.to_thread(ui)
        assert tap_node(root,lambda node:node.get('content-desc','').startswith(name+',')),'Synthetic source absent from native picker'
        await expect(page.locator('#toasts')).to_contain_text('已导入 1 张',timeout=30000)
        await settled(page)
        await page.locator('.thumbnail').last.click();await settled(page)
        await expect(page.locator('#image-name')).to_have_text(name)
        records=await page.evaluate('''async () => {const db=await new Promise((res,rej)=>{const r=indexedDB.open('mathslice',1);r.onsuccess=()=>res(r.result);r.onerror=()=>rej(r.error);});return await new Promise(res=>{const r=db.transaction('pages').objectStore('pages').getAll();r.onsuccess=()=>{db.close();res(r.result);};});}''')
        record=next(item for item in records if item['name']==name)
        source=record['source'];assert source['mediaUri'],source
        report['nativePicker']={'source':source,'width':record['width'],'height':record['height']}
        await page.locator('#settings').click()
        status=await native(page,'manageStatus')
        if not status['granted']:
            await page.locator('#authorize-media').click()
            root=await asyncio.to_thread(ui)
            tap_node(root,lambda node:node.get('resource-id','').endswith('/permission_allow_all_button') or node.get('resource-id','').endswith('/permission_allow_button'))
            root=await asyncio.to_thread(ui)
            assert tap_node(root,lambda node:node.get('text')=='Allow app to manage media'),'Media management page not found'
            adb('shell','input','keyevent','4')
            await expect(page.locator('#media-status')).to_contain_text('已授权',timeout=10000)
        report['mediaManagement']=await native(page,'manageStatus')
        assert report['mediaManagement']['granted']
        await page.locator('#auto-trash').check()
        await page.locator('#settings-form button[type="submit"]').click()
        await page.locator('#add-row').click();await settled(page)
        await page.locator('#export-all').click()
        await expect(page.locator('#toasts')).to_contain_text('来源图片已移入系统回收站',timeout=60000)
        await settled(page)
        after=adb('shell','content','query','--uri',source['mediaUri'],'--projection','_id:_display_name:is_trashed').decode()
        assert 'is_trashed=1' in after,after
        report['automaticTrash']='after all native image saves, source is_trashed=1; no per-image confirmation'
        await page.locator('#trash').click()
        row=page.locator('.trash-item').filter(has_text=name)
        await expect(row).to_be_visible()
        await row.locator('button').filter(has_text='恢复').click()
        await expect(page.locator('#toasts')).to_contain_text('已恢复 1 张',timeout=30000)
        after=adb('shell','content','query','--uri',source['mediaUri'],'--projection','_id:_display_name:is_trashed').decode()
        assert 'is_trashed=0' in after,after
        report['systemRestore']='source is_trashed=0; application copy and edit restored'
        await page.locator('#dialog-close').click()
        await page.locator('#settings').click()
        await page.locator('#auto-trash').uncheck()
        await page.locator('#settings-form button[type="submit"]').click()
        (ARTIFACTS/'android-source-restored.png').write_bytes(adb('exec-out','screencap','-p'))
        await browser.close()
    (ARTIFACTS/'android-source-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2))
    print(json.dumps(report,ensure_ascii=False,indent=2))


if __name__=='__main__':asyncio.run(main())
