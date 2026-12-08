"""Quick trim handle dragging, original resolution exports, undo, and refresh."""
import asyncio
import json
import os
import signal
import struct
import subprocess
import time
import urllib.request
from playwright.async_api import async_playwright, expect
from browser import ROOT, ARTIFACTS, png, settled, image_point

URL='http://127.0.0.1:4177'


async def crop_point(page,x,y):
    box=await page.locator('#crop-canvas').bounding_box()
    scale=min((box['width']-36)/1200,(box['height']-36)/1800)
    w,h=1200*scale,1800*scale
    return {'x':box['x']+(box['width']-w)/2+x*w,'y':box['y']+(box['height']-h)/2+y*h}


async def main():
    results=[]
    async with async_playwright() as p:
        browser=await p.chromium.launch(executable_path='/usr/bin/chromium',headless=True)
        for name,viewport in [('desktop',{'width':1365,'height':900}),('mobile',{'width':390,'height':844})]:
            context=await browser.new_context(viewport=viewport,accept_downloads=True)
            page=await context.new_page();await page.goto(URL);await settled(page)
            await page.evaluate("localStorage.setItem('mathslice:settings:v1',JSON.stringify({defaultRows:0,defaultCols:0}));")
            await page.reload();await settled(page)
            await page.locator('#file-input').set_input_files({'name':'crop-test.png','mimeType':'image/png','buffer':png()});await settled(page)
            await expect(page.locator('#add-col')).to_be_visible()
            await page.locator('#quick-crop').click()
            await page.evaluate('''() => {
                const canvas=document.querySelector('#crop-canvas');
                window.__cropCanvasSizeWrites=0;
                for(const property of ['width','height']){
                    const descriptor=Object.getOwnPropertyDescriptor(HTMLCanvasElement.prototype,property);
                    Object.defineProperty(canvas,property,{configurable:true,get(){return descriptor.get.call(this);},set(value){if(value===descriptor.get.call(this))window.__cropCanvasSizeWrites++;descriptor.set.call(this,value);}});
                }
            }''')
            for start,end in [((0,0),(.1,.1)),((1,1),(.9,.9))]:
                await page.mouse.move(**await crop_point(page,*start));await page.mouse.down()
                await page.mouse.move(**await crop_point(page,*end),steps=10);await page.mouse.up()
            await expect(page.locator('#crop-size')).to_have_text('保留 960 × 1440 原图像素')
            # Cancel restores the crop draft instead of applying a partial gesture.
            start=await crop_point(page,.9,.9);end=await crop_point(page,.85,.85)
            await page.mouse.move(**start);await page.mouse.down();await page.mouse.move(**end,steps=4)
            await expect(page.locator('#crop-size')).to_have_text('保留 900 × 1350 原图像素')
            await page.locator('#crop-canvas').dispatch_event('pointercancel',{'pointerId':1,'pointerType':'mouse'})
            await expect(page.locator('#crop-size')).to_have_text('保留 960 × 1440 原图像素')
            await page.mouse.up()
            resize_writes=await page.evaluate('window.__cropCanvasSizeWrites')
            assert resize_writes==0,resize_writes
            await page.locator('#crop-apply').click()
            await expect(page.locator('#image-info')).to_contain_text('裁边 960×1440')
            await page.locator('#undo').click()
            await expect(page.locator('#image-info')).not_to_contain_text('裁边')
            await page.locator('#redo').click()
            await expect(page.locator('#image-info')).to_contain_text('裁边 960×1440')
            await page.locator('#add-row').click();await settled(page)
            point=await image_point(page,.25,.25,960,1440)
            async with page.expect_download() as pending:
                await page.mouse.move(**point);await page.mouse.down();await page.wait_for_timeout(650);await page.mouse.up()
            download=await pending.value;path=ARTIFACTS/f'crop-{name}.png';await download.save_as(path);await settled(page)
            size=struct.unpack('>II',path.read_bytes()[16:24]);assert size==(960,720),size
            await page.reload();await settled(page)
            await expect(page.locator('#image-info')).to_contain_text('裁边 960×1440')
            await expect(page.locator('#image-info')).to_contain_text('2 个有效区域')
            results.append({'device':name,'crop':[960,1440],'export':size,'undoRedoAndReload':'passed','repeatedCanvasResizeWritesDuringDrag':resize_writes,'pointerCancel':'restored previous crop'})
            await context.close()
        await browser.close()
    (ARTIFACTS/'crop-report.json').write_text(json.dumps(results,ensure_ascii=False,indent=2));print(json.dumps(results,ensure_ascii=False,indent=2))


if __name__=='__main__':
    server=subprocess.Popen(['npm','run','dev','--','--host','127.0.0.1','--port','4177','--strictPort'],cwd=ROOT,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,start_new_session=True)
    try:
        for _ in range(150):
            try:urllib.request.urlopen(URL,timeout=.5).close();break
            except OSError:
                if server.poll() is not None:raise RuntimeError('Vite did not start')
                time.sleep(.1)
        asyncio.run(main())
    finally:os.killpg(server.pid,signal.SIGTERM);server.wait(timeout=10)
