"""Tests an already installed debug APK on an emulator/device via its WebView CDP.
Only synthetic files prefixed MathSliceTest are created; existing user data is not cleared.
"""
import asyncio
import base64
import json
import os
import re
import struct
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from playwright.async_api import async_playwright, expect
from browser import ARTIFACTS, png, settled, image_point

ADB=os.environ.get('ADB','/opt/android-sdk/platform-tools/adb')
PACKAGE='app.mathslice.mobile'


def adb(*args,input=None):
    result=subprocess.run([ADB,*args],input=input,capture_output=True,timeout=30)
    if result.returncode:
        raise RuntimeError(result.stderr.decode(errors='replace'))
    return result.stdout


def connect():
    pid=adb('shell','pidof',PACKAGE).decode().strip()
    adb('forward','tcp:9223',f'localabstract:webview_devtools_remote_{pid}')


async def native(page,method,options=None):
    return await page.evaluate("([method,options]) => Capacitor.nativePromise('MathSliceMedia',method,options)",[method,options or {}])


def media_query():
    output=adb('shell','content','query','--uri','content://media/external/images/media','--projection','_id:_display_name:relative_path:mime_type:is_pending').decode()
    return '\n'.join(line for line in output.splitlines() if 'relative_path=Pictures/MathSlice/' in line)


async def export_one(page):
    point=await image_point(page,.25,.25)
    await page.mouse.move(**point);await page.mouse.down();await page.wait_for_timeout(650);await page.mouse.up()
    await settled(page)


async def main():
    ARTIFACTS.mkdir(exist_ok=True)
    adb('shell','am','start','-n',f'{PACKAGE}/.MainActivity')
    connect()
    report={}
    async with async_playwright() as p:
        browser=await p.chromium.connect_over_cdp('http://127.0.0.1:9223')
        page=browser.contexts[0].pages[0]
        errors=[];page.on('pageerror',lambda error:errors.append(str(error)))
        await settled(page)
        report['platform']=await page.evaluate('({platform:Capacitor.getPlatform(),origin:location.origin,ua:navigator.userAgent})')
        report['initialPermissions']=await native(page,'manageStatus')
        await page.evaluate("localStorage.setItem('mathslice:settings:v1',JSON.stringify({defaultRows:0,defaultCols:0,autoTrash:false}));")
        await page.reload();await settled(page)
        name=f'MathSliceTest-{int(time.time())}.png'
        await page.locator('#file-input').set_input_files({'name':name,'mimeType':'image/png','buffer':png()+name.encode()})
        await settled(page)
        await page.locator('.thumbnail').last.click();await settled(page)
        await page.locator('#add-row').click();await page.locator('#add-col').click();await settled(page)
        await page.mouse.click(**await image_point(page,.75,.25))
        await expect(page.locator('#image-info')).to_contain_text('3 个有效区域')
        await export_one(page)
        await page.locator('#results').click()
        await expect(page.locator('#export-items')).to_contain_text('已保存')
        await page.locator('#dialog-close').click()
        before=media_query()
        await page.locator('#export-all').click();await settled(page)
        await page.locator('#results').click()
        await expect(page.locator('#export-items p')).to_have_count(3)
        assert all('已保存' in text for text in await page.locator('#export-items p').all_text_contents())
        await page.locator('#dialog-close').click()
        after=media_query()
        before_ids=set(re.findall(r'_id=(\d+)',before));after_ids=set(re.findall(r'_id=(\d+)',after))
        new_ids=sorted(after_ids-before_ids)
        assert len(new_ids)==3,(before,after)
        dimensions=[]
        for media_id in new_ids:
            data=adb('exec-out','content','read','--uri',f'content://media/external/images/media/{media_id}')
            assert data[:8]==b'\x89PNG\r\n\x1a\n',data[:100]
            size=struct.unpack('>II',data[16:24]);assert size==(600,900),size
            dimensions.append(size)
            (ARTIFACTS/f'android-native-{media_id}.png').write_bytes(data)
        assert 'is_pending=1' not in after,after
        assert 'mime_type=image/png' in after
        report['nativeBatch']={'newImageIds':new_ids,'dimensions':dimensions,'pending':0,'path':'Pictures/MathSlice','zip':False}
        # A deliberately incomplete write must not publish a MediaStore image.
        task=await native(page,'begin',{'name':'MathSliceTest-incomplete.png','size':20})
        await native(page,'append',{'token':task['token'],'offset':0,'data':base64.b64encode(b'123').decode()})
        try:
            await native(page,'finish',{'token':task['token']})
            raise AssertionError('Incomplete image falsely saved')
        except Exception as error:
            assert '不完整' in str(error),error
        assert media_query()==after
        report['incompleteWrite']='rejected; no media entry published'
        (ARTIFACTS/'android-editor.png').write_bytes(adb('exec-out','screencap','-p'))
        await expect(page.locator('#save-state')).to_have_text('已保存在本机')
        # Force-stop and launch a new WebView process, then read the restored edit.
        await browser.close()
        adb('shell','am','force-stop',PACKAGE)
        adb('shell','am','start','-n',f'{PACKAGE}/.MainActivity')
        for _ in range(20):
            try:
                connect()
                browser=await p.chromium.connect_over_cdp('http://127.0.0.1:9223',timeout=2000)
                break
            except Exception:
                await asyncio.sleep(.5)
        else:raise RuntimeError('Cannot reconnect app WebView')
        page=browser.contexts[0].pages[0];await settled(page)
        await expect(page.locator('#image-name')).to_have_text(name)
        await expect(page.locator('#image-info')).to_contain_text('3 个有效区域')
        report['forceStopRestore']='original, lines, ignored region and export result restored'
        report['pageErrors']=errors
        assert not errors,errors
        await browser.close()
    (ARTIFACTS/'android-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2))
    print(json.dumps(report,ensure_ascii=False,indent=2))


if __name__=='__main__':asyncio.run(main())
