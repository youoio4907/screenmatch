"""Capture public mobile-web viewports; never fabricate browser chrome or page content."""
import argparse
import asyncio
import hashlib
import json
from datetime import datetime
from pathlib import Path
from urllib.parse import urlparse
from zoneinfo import ZoneInfo

from PIL import Image, ImageStat
from playwright.async_api import async_playwright

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT if ROOT.name == 'mobile70_2026-11-24' else ROOT / 'datasets' / 'mobile70_2026-11-24'
RESEARCH = ROOT / 'outputs' / '.mobile70_research'
UA = ('Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 '
      '(KHTML, like Gecko) Chrome/158.0.0.0 Mobile Safari/537.36')
VIEWPORTS = [(390, 844), (412, 915)]
BAD = ['서비스 접속이 차단되었습니다', '현재 접속하신 단말에서는 접속이 불가능',
       'Access Denied', 'ERR_ACCESS_DENIED', 'Verify you are human', '사이트에 연결할 수 없음']

async def collect(config, only=None):
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT/'records').mkdir(exist_ok=True)
    (RESEARCH/'rejected').mkdir(parents=True, exist_ok=True)
    async with async_playwright() as p:
        browser = await p.chromium.launch(executable_path='/usr/bin/google-chrome', headless=True)
        sem = asyncio.Semaphore(3)
        locks = {}
        async def capture_source(src):
            if only and src['brand_id'] not in only:
                return
            if src.get('capture_driver') == 'chrome_cua':
                print(f"MANUAL {src['source_id']}: captured through interactive Chrome; not replayed by this script",flush=True)
                return
            host = urlparse(src['url']).hostname
            lock = locks.setdefault(host, asyncio.Lock())
            async with lock, sem:
                for width,height in VIEWPORTS:
                    image_id=f"{src['source_id']}_w{width}"
                    record_file=OUT/'records'/f'{image_id}.json'
                    if record_file.exists():
                        continue
                    context=await browser.new_context(viewport={'width':width,'height':height},
                        device_scale_factor=1,is_mobile=True,has_touch=True,user_agent=UA,
                        locale='ko-KR',timezone_id='Asia/Seoul')
                    page=await context.new_page()
                    page.on('dialog', lambda dialog: dialog.dismiss())
                    record={**src,'image_id':image_id,'capture_group':src['source_id'],
                        'viewport_css':{'width':width,'height':height},'device_scale_factor':1,
                        'capture_method':'chromium_mobile_emulation','browser_chrome_included':False,
                        'physical_device':False,'is_synthetic':False,'is_augmented':False,
                        'user_agent':UA,'browser_version':browser.version,
                        'captured_at':datetime.now(ZoneInfo('Asia/Seoul')).isoformat()}
                    try:
                        response=await page.goto(src['url'],wait_until='domcontentloaded',timeout=45000)
                        await page.wait_for_timeout(3000)
                        try: await page.evaluate('()=>document.fonts.ready')
                        except Exception: pass
                        record.update(final_url=page.url,final_host=urlparse(page.url).hostname,
                            http_status=response.status if response else None,title=await page.title())
                        body=await page.locator('body').inner_text(timeout=10000)
                        record['visible_text_excerpt']=body[:350]
                        record['document_text_length']=len(body)
                        record['page_dimensions']=await page.evaluate('()=>({innerWidth,innerHeight,scrollWidth:document.documentElement.scrollWidth,scrollHeight:document.documentElement.scrollHeight})')
                        issues=[]
                        if record['http_status'] and record['http_status']>=400: issues.append('http_error')
                        if any(s.lower() in body.lower() for s in BAD): issues.append('access_blocked')
                        if len(body.strip())<15: issues.append('too_little_text')
                        if issues:
                            record['rejection_reasons']=issues
                            await page.screenshot(path=str(RESEARCH/'rejected'/f'{image_id}.png'))
                            (RESEARCH/'rejected'/f'{image_id}.json').write_text(json.dumps(record,ensure_ascii=False,indent=2))
                            print(f'REJECT {image_id}: {issues}',flush=True)
                            continue
                        relative=Path('images')/src['split']/src['brand_id']/f'{image_id}.png'
                        path=OUT/relative
                        path.parent.mkdir(parents=True,exist_ok=True)
                        await page.screenshot(path=str(path),full_page=False)
                        record['file']=str(relative)
                        record['sha256']=hashlib.sha256(path.read_bytes()).hexdigest()
                        im=Image.open(path)
                        record['image_size']=list(im.size)
                        record['pixel_stddev']=ImageStat.Stat(im.convert('RGB')).stddev
                        record['quality_review']='pending_visual_review'
                        record_file.write_text(json.dumps(record,ensure_ascii=False,indent=2))
                        print(f"OK {image_id} {src['split']} {record['title'][:50]}",flush=True)
                    except Exception as e:
                        record['error']=str(e)[:1000]
                        (RESEARCH/'rejected'/f'{image_id}.json').write_text(json.dumps(record,ensure_ascii=False,indent=2))
                        print(f'ERROR {image_id}: {str(e)[:180]}',flush=True)
                    finally:
                        await context.close()
        await asyncio.gather(*(capture_source(s) for s in config))
        await browser.close()

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--sources',default=str(Path(__file__).with_name('mobile70_sources.json')))
    parser.add_argument('--only',nargs='*')
    args=parser.parse_args()
    asyncio.run(collect(json.loads((ROOT/args.sources).read_text()),args.only))
