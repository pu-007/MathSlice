"""Real Chromium checks. Starts an isolated Vite server; no downloaded test browsers needed."""
import asyncio
import base64
import json
import os
from pathlib import Path
import struct
import subprocess
import time
import urllib.request
import zlib
import zipfile

from playwright.async_api import async_playwright, expect

ROOT = Path(__file__).resolve().parent.parent
ARTIFACTS = ROOT / 'artifacts'
URL = os.environ.get('MATHSLICE_TEST_URL', 'http://127.0.0.1:4175')


def png(width=1200, height=1800):
    def chunk(kind, data):
        return struct.pack('>I', len(data)) + kind + data + struct.pack('>I', zlib.crc32(kind + data) & 0xffffffff)
    upper = b'\0' + bytes([230, 45, 40]) * (width // 2) + bytes([30, 180, 70]) * (width - width // 2)
    lower = b'\0' + bytes([40, 70, 230]) * (width // 2) + bytes([240, 200, 20]) * (width - width // 2)
    pixels = upper * (height // 2) + lower * (height - height // 2)
    return b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', width, height, 8, 2, 0, 0, 0)) + chunk(b'IDAT', zlib.compress(pixels)) + chunk(b'IEND', b'')


async def settled(page):
    await expect(page.locator('#loading')).to_be_hidden(timeout=30000)
    await page.evaluate('() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))')


async def image_point(page, x, y, width=1200, height=1800):
    box = await page.locator('#canvas').bounding_box()
    scale = min((box['width'] - 40) / width, (box['height'] - 30) / height)
    w, h = width * scale, height * scale
    return {'x': box['x'] + (box['width'] - w) / 2 + x * w, 'y': box['y'] + (box['height'] - h) / 2 + y * h}


async def click_cell(page, x, y):
    await page.mouse.click(**await image_point(page, x, y))


async def export_cell(page, x, y):
    point = await image_point(page,x,y)
    if await page.evaluate('navigator.maxTouchPoints > 0'):
        cdp = await page.context.new_cdp_session(page)
        await cdp.send('Input.dispatchTouchEvent',{'type':'touchStart','touchPoints':[point]})
        await page.wait_for_timeout(650)
        await cdp.send('Input.dispatchTouchEvent',{'type':'touchEnd','touchPoints':[]})
        await cdp.detach()
        return
    await page.mouse.move(**point)
    await page.mouse.down()
    await page.wait_for_timeout(650)
    await page.mouse.up()


async def check():
    ARTIFACTS.mkdir(exist_ok=True)
    report = []
    async with async_playwright() as p:
        browser = await p.chromium.launch(executable_path=os.environ.get('CHROMIUM_PATH', '/usr/bin/chromium'), headless=True)
        for name, viewport, mobile in [('desktop', {'width':1365,'height':900}, False), ('mobile', {'width':390,'height':844}, True)]:
            context = await browser.new_context(viewport=viewport, is_mobile=mobile, has_touch=mobile, accept_downloads=True, device_scale_factor=2 if mobile else 1)
            page = await context.new_page()
            errors = []
            page.on('pageerror', lambda e: errors.append(str(e)))
            await page.goto(URL)
            await page.evaluate("localStorage.setItem('mathslice:settings:v1',JSON.stringify({defaultRows:0,defaultCols:0}));")
            await page.reload()
            await settled(page)
            await expect(page.locator('#empty')).to_be_visible()
            if mobile:
                await page.screenshot(path=str(ARTIFACTS / 'empty-mobile.png'))
            await page.locator('#file-input').set_input_files({'name':'数学作业.png','mimeType':'image/png','buffer':png()})
            await settled(page)
            await expect(page.locator('#image-info')).to_contain_text('1200 × 1800')
            await page.locator('#add-row').click()
            await page.locator('#add-col').click()
            await settled(page)
            await expect(page.locator('#image-info')).to_contain_text('4 个有效区域')
            await click_cell(page, 0.75, 0.25)
            await expect(page.locator('#image-info')).to_contain_text('3 个有效区域')
            await page.locator('#undo').click()
            await expect(page.locator('#image-info')).to_contain_text('4 个有效区域')
            await page.locator('#redo').click()
            await expect(page.locator('#image-info')).to_contain_text('3 个有效区域')
            async with page.expect_download() as download_info:
                await export_cell(page, 0.25, 0.25)
            download = await download_info.value
            destination = ARTIFACTS / f'{name}-crop.png'
            await download.save_as(destination)
            data = destination.read_bytes()
            dimensions = struct.unpack('>II', data[16:24])
            assert dimensions == (600,900), dimensions
            content = await page.evaluate('''async encoded => {const b=Uint8Array.from(atob(encoded),c=>c.charCodeAt(0));const im=await createImageBitmap(new Blob([b],{type:'image/png'}));const c=document.createElement('canvas');c.width=im.width;c.height=im.height;const x=c.getContext('2d');x.drawImage(im,0,0);const pixel=[...x.getImageData(300,450,1,1).data];im.close();return pixel;}''',base64.b64encode(data).decode())
            assert content == [230,45,40,255], content
            await settled(page)
            start = await image_point(page, 0.1, 0.5)
            end = await image_point(page, 0.1, 0.4)
            if mobile:
                cdp = await context.new_cdp_session(page)
                await cdp.send('Input.dispatchTouchEvent',{'type':'touchStart','touchPoints':[start]})
                await cdp.send('Input.dispatchTouchEvent',{'type':'touchMove','touchPoints':[end]})
                await cdp.send('Input.dispatchTouchEvent',{'type':'touchEnd','touchPoints':[]})
            else:
                await page.mouse.move(**start)
                await page.mouse.down()
                await page.mouse.move(**end,steps=8)
                await page.mouse.up()
            await settled(page)
            async with page.expect_download() as download_info:
                await export_cell(page,0.25,0.2)
            dragged = await download_info.value
            await dragged.save_as(ARTIFACTS / f'{name}-dragged.png')
            dragged_dims = struct.unpack('>II',(ARTIFACTS / f'{name}-dragged.png').read_bytes()[16:24])
            assert dragged_dims[0] == 600 and abs(dragged_dims[1]-720) <= 1, dragged_dims
            await settled(page)
            line = await image_point(page,0.1,0.4)
            await page.mouse.click(**line)
            await page.locator('#delete-line').click()
            await expect(page.locator('#image-info')).to_contain_text('2 个有效区域')
            await page.locator('#undo').click()
            await expect(page.locator('#image-info')).to_contain_text('3 个有效区域')
            await page.screenshot(path=str(ARTIFACTS / f'editor-{name}.png'))
            layout = await page.evaluate('''() => ({overflow:document.documentElement.scrollWidth>innerWidth,toolbarBottom:document.querySelector('#toolbar').getBoundingClientRect().bottom,viewport:innerHeight,canvasHeight:document.querySelector('#canvas').getBoundingClientRect().height})''')
            assert not layout['overflow'],layout
            assert layout['toolbarBottom'] <= layout['viewport']+1,layout
            assert layout['canvasHeight'] > 150,layout
            await page.locator('#settings').click()
            await page.locator('#default-rows').fill('1')
            await page.locator('#settings-form button[type="submit"]').click()
            await page.locator('#file-input').set_input_files({'name':'第二页.png','mimeType':'image/png','buffer':png(1000,1600)})
            await settled(page)
            await expect(page.locator('#page-number')).to_have_text('1 / 2')
            await page.locator('#next').click()
            await settled(page)
            await expect(page.locator('#image-info')).to_contain_text('2 个有效区域')
            await page.locator('#copy').click()
            await expect(page.locator('#image-info')).to_contain_text('4 个有效区域')
            await page.locator('#undo').click()
            await expect(page.locator('#image-info')).to_contain_text('2 个有效区域')
            swipe_start = await image_point(page,.1,.2,1000,1600)
            swipe_end = await image_point(page,.9,.2,1000,1600)
            await page.mouse.move(**swipe_start)
            await page.mouse.down()
            await page.mouse.move(**swipe_end,steps=10)
            await page.mouse.up()
            await settled(page)
            await expect(page.locator('#page-number')).to_have_text('1 / 2')
            await expect(page.locator('#image-info')).to_contain_text('3 个有效区域')
            async with page.expect_download() as zip_download:
                await page.locator('#export-all').click()
            archive_download = await zip_download.value
            archive_path = ARTIFACTS / f'{name}-batch.zip'
            await archive_download.save_as(archive_path)
            with zipfile.ZipFile(archive_path) as archive:
                assert len(archive.namelist()) == 3,archive.namelist()
                assert len(set(archive.namelist())) == 3
                zip_sizes = [struct.unpack('>II',archive.read(entry)[16:24]) for entry in archive.namelist()]
                assert sorted(zip_sizes) == [(600,720),(600,1080),(600,1080)],zip_sizes
                assert archive.testzip() is None
            await settled(page)
            await page.locator('#file-input').set_input_files({'name':'重复.png','mimeType':'image/png','buffer':png()})
            await settled(page)
            await expect(page.locator('#page-number')).to_have_text('1 / 2')
            await expect(page.locator('#toasts')).to_contain_text('跳过 1 张重复图片')
            await page.locator('#file-input').set_input_files({'name':'broken.heic','mimeType':'image/heic','buffer':b'not-a-supported-image'})
            await settled(page)
            await expect(page.locator('#image-name')).to_have_text('数学作业.png')
            await expect(page.locator('#toasts')).to_contain_text('HEIC')
            await page.reload()
            await settled(page)
            await expect(page.locator('#page-number')).to_have_text('1 / 2')
            await expect(page.locator('#image-info')).to_contain_text('3 个有效区域')
            await expect(page.locator('#save-state')).to_have_text('已保存在本机')
            await page.locator('#archive').click()
            await settled(page)
            await expect(page.locator('#image-name')).to_have_text('第二页.png')
            await page.reload()
            await settled(page)
            await page.locator('#trash').click()
            await expect(page.locator('.trash-item strong')).to_have_text('数学作业.png')
            await page.locator('.trash-actions button').filter(has_text='恢复').click()
            await expect(page.locator('#trash-list')).to_contain_text('回收站是空的')
            await page.locator('#dialog-close').click()
            await page.locator('#prev').click()
            await settled(page)
            await expect(page.locator('#image-info')).to_contain_text('3 个有效区域')
            async with page.expect_download() as recovered_download:
                await export_cell(page,.25,.2)
            recovered_file = await recovered_download.value
            await recovered_file.save_as(ARTIFACTS / f'{name}-recovered.png')
            recovered_dims = struct.unpack('>II',(ARTIFACTS / f'{name}-recovered.png').read_bytes()[16:24])
            assert recovered_dims == (600,720),recovered_dims
            await settled(page)
            await page.locator('#archive').click()
            await settled(page)
            await page.locator('#trash').click()
            await page.locator('.trash-actions button').filter(has_text='彻底删除').click()
            await page.locator('#confirm-delete').click()
            await expect(page.locator('#trash-list')).to_contain_text('回收站是空的')
            await page.locator('#dialog-close').click()
            counts = await page.evaluate('''async () => {const db=await new Promise((resolve,reject)=>{const r=indexedDB.open('mathslice',1);r.onsuccess=()=>resolve(r.result);r.onerror=()=>reject(r.error);});const values={};for(const name of ['pages','trash','assets','thumbs']){values[name]=await new Promise((resolve,reject)=>{const r=db.transaction(name).objectStore(name).count();r.onsuccess=()=>resolve(r.result);r.onerror=()=>reject(r.error);});}db.close();return values;}''')
            assert counts == {'pages':1,'trash':0,'assets':1,'thumbs':1},counts
            assert not errors, errors
            report.append({'device':name,'singleCrop':dimensions,'pixel':content,'draggedCrop':dragged_dims,'layout':layout,'queue':'independent edits, copy, undo, swipe passed','zipEntries':zip_sizes,'duplicateAndUnsupported':'passed','persistence':'reload and trash restore passed','recoveredCrop':recovered_dims,'afterPermanentDelete':counts,'pageErrors':errors})
            await context.close()
        await browser.close()
    (ARTIFACTS / 'browser-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2))
    print(json.dumps(report,ensure_ascii=False,indent=2))


if __name__ == '__main__':
    server = None
    try:
        if 'MATHSLICE_TEST_URL' not in os.environ:
            server = subprocess.Popen(['npm','run','dev','--','--host','127.0.0.1','--port','4175','--strictPort'],cwd=ROOT,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,start_new_session=True)
            for attempt in range(150):
                try:
                    urllib.request.urlopen(URL,timeout=.5).close()
                    break
                except OSError:
                    if server.poll() is not None:
                        raise RuntimeError('Vite server failed to start')
                    time.sleep(.1)
            else:
                raise RuntimeError('Vite server startup timed out')
        asyncio.run(check())
    finally:
        if server:
            import signal
            try: os.killpg(server.pid,signal.SIGTERM)
            except ProcessLookupError: pass
            server.wait(timeout=10)
