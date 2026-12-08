"""Compare the same synthetic scan exports on installed Android APKs.
Only runs on a local emulator; keeps existing app data and source images.
"""
import asyncio
import io
import json
import os
import time
from PIL import Image, ImageDraw
from playwright.async_api import async_playwright, expect
from android import adb, connect, native, PACKAGE
from browser import ARTIFACTS, settled


def scan(width, height):
    image = Image.effect_noise((width, height), 12).convert('RGB')
    draw = ImageDraw.Draw(image)
    for y in range(60, height - 30, 55):
        draw.text((60, y), f'MathSlice synthetic scan: x^2 + y^2 = 1; row {y}', fill=(25, 25, 25), font_size=26)
    output = io.BytesIO()
    image.save(output, 'JPEG', quality=94)
    return output.getvalue()


async def main():
    serial = adb('get-serialno').decode().strip()
    if not serial.startswith('emulator-'):
        raise RuntimeError('Performance fixture only runs on a local emulator')
    adb('shell', 'am', 'start', '-n', f'{PACKAGE}/.MainActivity')
    connect()
    ARTIFACTS.mkdir(exist_ok=True)
    report = {'device': serial, 'label': os.environ.get('MATHSLICE_PERF_LABEL', 'current'), 'cases': []}
    async with async_playwright() as p:
        browser = await p.chromium.connect_over_cdp('http://127.0.0.1:9223')
        page = browser.contexts[0].pages[0]
        await page.evaluate("localStorage.setItem('mathslice:settings:v1',JSON.stringify({defaultRows:3,defaultCols:0,autoTrash:false}));")
        await page.reload()
        await settled(page)
        # A later APK can show its permission introduction before the editor.
        if await page.locator('#permission-skip').count():
            await page.locator('#permission-skip').click()
        errors = []
        page.on('pageerror', lambda error: errors.append(str(error)))
        for width, height in [(2000, 3000), (4000, 6000)]:
            name = f'MathSliceTestPerf-{report["label"]}-{width}-{time.time_ns()}.jpg'
            data = await asyncio.to_thread(scan, width, height)
            await page.locator('#file-input').set_input_files({'name': name, 'mimeType': 'image/jpeg', 'buffer': data})
            await settled(page)
            await page.locator('.thumbnail').last.click()
            await settled(page)
            await expect(page.locator('#image-info')).to_contain_text('4 个有效区域')
            await page.evaluate('''() => {
                window.__perf=[];
                if (!window.__perfNative) {
                    window.__perfNative=Capacitor.nativePromise;
                    Capacitor.nativePromise=async function(plugin,method,options) {
                        const start=performance.now();
                        try { return await window.__perfNative.call(this,plugin,method,options); }
                        finally { window.__perf.push({method,ms:performance.now()-start}); }
                    };
                    const original=HTMLCanvasElement.prototype.toBlob;
                    HTMLCanvasElement.prototype.toBlob=function(callback,...args) {
                        const start=performance.now();
                        return original.call(this,blob=>{window.__perf.push({method:'canvas.toBlob',ms:performance.now()-start,bytes:blob?.size});callback(blob);},...args);
                    };
                }
            }''')
            started = time.perf_counter()
            await page.locator('#export-all').click()
            await expect(page.locator('#loading')).to_be_hidden(timeout=180000)
            seconds = time.perf_counter() - started
            await page.locator('#results').click()
            texts = await page.locator('#export-items p').all_text_contents()
            assert len(texts) == 4 and all('已保存' in text for text in texts), texts
            await page.locator('#dialog-close').click()
            stages = await page.evaluate('window.__perf')
            report['cases'].append({'source': [width, height], 'sourceBytes': len(data), 'totalSeconds': round(seconds, 3), 'secondsPerImage': round(seconds / 4, 3), 'stages': stages})
        report['pageErrors'] = errors
        assert not errors, errors
        await browser.close()
    path = ARTIFACTS / f'android-performance-{report["label"]}.json'
    path.write_text(json.dumps(report, ensure_ascii=False, indent=2))
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    asyncio.run(main())
