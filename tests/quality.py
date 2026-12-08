"""EXIF, real large-image exports and persistence fault injection in Chromium."""
import asyncio
import io
import json
import os
from pathlib import Path
import signal
import struct
import subprocess
import time
import urllib.request
from PIL import Image, ImageOps
from playwright.async_api import async_playwright, expect
from browser import ROOT, ARTIFACTS, png, settled, image_point

URL='http://127.0.0.1:4176'


async def long_export(page,x=.25,y=.25,width=320,height=200):
    point=await image_point(page,x,y,width,height)
    async with page.expect_download(timeout=60000) as pending:
        await page.mouse.move(**point)
        await page.mouse.down()
        await page.wait_for_timeout(650)
        await page.mouse.up()
    download=await pending.value
    await settled(page)
    return download


async def main():
    ARTIFACTS.mkdir(exist_ok=True)
    report={'exif':[],'largeImages':[]}
    async with async_playwright() as p:
        browser=await p.chromium.launch(executable_path='/usr/bin/chromium',headless=True)
        context=await browser.new_context(viewport={'width':1365,'height':900},accept_downloads=True)
        page=await context.new_page()
        errors=[]
        page.on('pageerror',lambda error:errors.append(str(error)))
        await page.goto(URL)
        await settled(page)
        await page.evaluate("localStorage.setItem('mathslice:settings:v1',JSON.stringify({defaultRows:0,defaultCols:0}));")
        await page.reload()
        await settled(page)
        source=Image.new('RGB',(320,200))
        for box,color in [((0,0,160,100),(230,45,40)),((160,0,320,100),(30,180,70)),((0,100,160,200),(40,70,230)),((160,100,320,200),(240,200,20))]:
            source.paste(color,box)
        for orientation in range(1,9):
            exif=Image.Exif();exif[274]=orientation
            buffer=io.BytesIO();source.save(buffer,format='JPEG',quality=96,exif=exif)
            data=buffer.getvalue()
            expected=ImageOps.exif_transpose(Image.open(io.BytesIO(data)))
            await page.locator('#file-input').set_input_files({'name':f'exif-{orientation}.jpg','mimeType':'image/jpeg','buffer':data})
            await settled(page)
            await page.locator('.thumbnail').last.click()
            await settled(page)
            width,height=expected.size
            await expect(page.locator('#image-info')).to_contain_text(f'{width} × {height}')
            download=await long_export(page,width=width,height=height)
            path=ARTIFACTS/f'exif-{orientation}.png'
            await download.save_as(path)
            actual=Image.open(path).convert('RGB')
            assert actual.size == expected.size,(orientation,actual.size,expected.size)
            points=[(width//4,height//4),(width*3//4,height//4),(width//4,height*3//4),(width*3//4,height*3//4)]
            for point in points:
                assert max(abs(a-b) for a,b in zip(actual.getpixel(point),expected.getpixel(point)))<=3,(orientation,point)
            report['exif'].append({'orientation':orientation,'size':actual.size,'fourCornerContent':'passed'})
        for width,height in [(2000,3000),(4000,6000),(6000,8000)]:
            started=time.perf_counter()
            await page.locator('#file-input').set_input_files({'name':f'large-{width}x{height}.png','mimeType':'image/png','buffer':png(width,height)})
            await settled(page)
            await page.locator('.thumbnail').last.click()
            await settled(page)
            imported=time.perf_counter()-started
            await page.locator('#add-row').click()
            await page.locator('#add-col').click()
            await settled(page)
            start=await image_point(page,.1,.5,width,height)
            end=await image_point(page,.1,.4,width,height)
            started=time.perf_counter()
            await page.mouse.move(**start);await page.mouse.down();await page.mouse.move(**end,steps=30);await page.mouse.up()
            drag=time.perf_counter()-started
            await settled(page)
            started=time.perf_counter()
            output=await long_export(page,x=.25,y=.2,width=width,height=height)
            path=ARTIFACTS/f'large-{width}x{height}-crop.png'
            await output.save_as(path)
            elapsed=time.perf_counter()-started
            dimensions=struct.unpack('>II',path.read_bytes()[16:24])
            assert dimensions[0] == width//2 and abs(dimensions[1]-round(height*.4))<=1,dimensions
            report['largeImages'].append({'source':[width,height],'crop':dimensions,'importAndSwitchSeconds':round(imported,3),'drag30EventsSeconds':round(drag,3),'exportIncludingLongPressSeconds':round(elapsed,3),'note':'WSL Chromium, not physical phone'})
        # Inject failure after assets/thumbs are queued, proving cross-store rollback.
        await page.evaluate('''() => {window.__originalAdd=IDBObjectStore.prototype.add;IDBObjectStore.prototype.add=function(value,...args){if(this.name==='pages')throw new DOMException('injected quota failure','QuotaExceededError');return window.__originalAdd.call(this,value,...args);};}''')
        before=await page.locator('#page-number').text_content()
        await page.locator('#file-input').set_input_files({'name':'quota-test.png','mimeType':'image/png','buffer':png(90,100)})
        await settled(page)
        await expect(page.locator('#toasts')).to_contain_text('injected quota failure')
        assert await page.locator('#page-number').text_content()==before
        await page.evaluate('() => {IDBObjectStore.prototype.add=window.__originalAdd;}')
        # Edit persistence fails, stays dirty, and recovers with the explicit retry button.
        await page.evaluate('''() => {window.__originalPut=IDBObjectStore.prototype.put;IDBObjectStore.prototype.put=function(value,...args){if(this.name==='pages')throw new DOMException('injected edit failure','QuotaExceededError');return window.__originalPut.call(this,value,...args);};}''')
        await page.mouse.click(**await image_point(page,.25,.2,6000,8000))
        await expect(page.locator('#save-state')).to_have_text('尚未保存 · 点此重试')
        await page.evaluate('() => {IDBObjectStore.prototype.put=window.__originalPut;}')
        await page.locator('#save-state').click()
        await expect(page.locator('#save-state')).to_have_text('已保存在本机')
        await page.reload();await settled(page)
        await expect(page.locator('#image-info')).to_contain_text('3 个有效区域')
        report['storageFaults']='Import transaction rolled back; failed edit stayed dirty; retry and reload recovered state'
        assert not errors,errors
        report['pageErrors']=errors
        await context.close();await browser.close()
    (ARTIFACTS/'quality-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2))
    print(json.dumps(report,ensure_ascii=False,indent=2))


if __name__=='__main__':
    server=subprocess.Popen(['npm','run','dev','--','--host','127.0.0.1','--port','4176','--strictPort'],cwd=ROOT,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,start_new_session=True)
    try:
        for _ in range(150):
            try:
                urllib.request.urlopen(URL,timeout=.5).close();break
            except OSError:
                if server.poll() is not None:raise RuntimeError('Vite did not start')
                time.sleep(.1)
        asyncio.run(main())
    finally:
        os.killpg(server.pid,signal.SIGTERM);server.wait(timeout=10)
