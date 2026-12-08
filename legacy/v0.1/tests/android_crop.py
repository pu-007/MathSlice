"""Actual Android WebView touch trimming, native crop save and refresh."""
import asyncio
import json
import re
import struct
import time
from playwright.async_api import async_playwright, expect
from android import adb, connect, media_query
from browser import ARTIFACTS, png, settled, image_point
from crop_browser import crop_point


async def main():
    connect()
    async with async_playwright() as p:
        browser=await p.chromium.connect_over_cdp('http://127.0.0.1:9223')
        page=browser.contexts[0].pages[0];await settled(page)
        if await page.locator('#dialog-close').count():await page.locator('#dialog-close').click()
        await page.evaluate("localStorage.setItem('mathslice:settings:v1',JSON.stringify({defaultRows:0,defaultCols:0,autoTrash:false}));")
        await page.reload();await settled(page)
        name=f'MathSliceTestCrop-{int(time.time())}.png'
        await page.locator('#file-input').set_input_files({'name':name,'mimeType':'image/png','buffer':png()+name.encode()});await settled(page)
        await page.locator('.thumbnail').last.click();await settled(page)
        await page.locator('#quick-crop').click()
        cdp=await page.context.new_cdp_session(page)
        for start,end in [((0,0),(.1,.1)),((1,1),(.9,.9))]:
            a,b=await crop_point(page,*start),await crop_point(page,*end)
            await cdp.send('Input.dispatchTouchEvent',{'type':'touchStart','touchPoints':[a]})
            for step in range(1,11):
                point={axis:a[axis]+(b[axis]-a[axis])*step/10 for axis in ['x','y']}
                await cdp.send('Input.dispatchTouchEvent',{'type':'touchMove','touchPoints':[point]})
            await cdp.send('Input.dispatchTouchEvent',{'type':'touchEnd','touchPoints':[]})
        await expect(page.locator('#crop-size')).to_have_text('保留 960 × 1440 原图像素')
        await page.locator('#crop-apply').click()
        await page.locator('#add-row').click();await settled(page)
        before=set(re.findall(r'_id=(\d+)',media_query()))
        point=await image_point(page,.25,.25,960,1440)
        await cdp.send('Input.dispatchTouchEvent',{'type':'touchStart','touchPoints':[point]})
        await page.wait_for_timeout(650)
        await cdp.send('Input.dispatchTouchEvent',{'type':'touchEnd','touchPoints':[]})
        await settled(page)
        await page.locator('#results').click()
        await expect(page.locator('#export-items')).to_contain_text('已保存')
        await page.locator('#dialog-close').click()
        after=set(re.findall(r'_id=(\d+)',media_query()))
        created=after-before;assert len(created)==1,created
        media_id=created.pop()
        data=adb('exec-out','content','read','--uri',f'content://media/external/images/media/{media_id}')
        size=struct.unpack('>II',data[16:24]);assert size==(960,720),size
        (ARTIFACTS/'android-trimmed.png').write_bytes(data)
        await page.reload();await settled(page)
        await expect(page.locator('#image-info')).to_contain_text('裁边 960×1440')
        await expect(page.locator('#image-info')).to_contain_text('2 个有效区域')
        (ARTIFACTS/'android-crop-screen.png').write_bytes(adb('exec-out','screencap','-p'))
        report={'device':'Android API 37 emulator','touchCrop':[960,1440],'nativeOutput':size,'reload':'crop and row restored'}
        (ARTIFACTS/'android-crop-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2));print(json.dumps(report,ensure_ascii=False,indent=2))
        await browser.close()


if __name__=='__main__':asyncio.run(main())
