import { chromium } from 'playwright';
import { execFileSync } from 'node:child_process';
import { existsSync } from 'node:fs';

const SOURCE = '/tmp/ravnex-smoke.mp4';
if (!existsSync(SOURCE)) {
  execFileSync('ffmpeg', [
    '-hide_banner', '-loglevel', 'error', '-y',
    '-f', 'lavfi', '-i', 'testsrc2=size=160x284:rate=24:duration=2',
    '-f', 'lavfi', '-i', 'sine=frequency=440:duration=2',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p',
    '-c:a', 'aac', '-shortest', SOURCE,
  ], { stdio: 'inherit', timeout: 45000 });
}
const browser = await chromium.launch({ headless: true, args: [
  '--enable-features=WebCodecs',
  '--use-gl=angle',
] });
const page = await browser.newPage({ viewport: { width: 390, height: 840 } });
page.on('console', x => { if (x.type() === 'error') console.log('BROWSER ERROR:', x.text()); });
page.on('pageerror', x => console.log('BROWSER CRASH:', x.message));
try {
  await page.goto('http://127.0.0.1:5173/#app', { waitUntil: 'networkidle', timeout: 40000 });
  await page.getByText('Video Kes & MP4 Al').waitFor({ timeout: 20000 });
  await page.locator('input[type=file]').setInputFiles(SOURCE);
  await page.getByText('Kaynak süresi:').waitFor({ timeout: 40000 });
  // Exercise the caption-compositing pipeline, not just a bare transcode.
  await page.getByPlaceholder('Örn. Bunu kimse beklemiyordu...').fill('RAVNEX Türkçe altyazı');
  await page.getByText('MP4 oluştur', {exact:true}).click();
  await Promise.race([
    page.getByText('Videoyu indir', {exact:true}).waitFor({timeout: 120000}).then(()=>true),
    page.locator('[role="alert"]').waitFor({timeout: 120000}).then(async()=>{throw new Error('App reports: '+await page.locator('[role="alert"]').innerText());})
  ]);
  const href = await page.getByText('Videoyu indir',{exact:true}).getAttribute('href');
  if (!href?.startsWith('blob:')) throw new Error('No MP4 blob download');
  const details = await page.evaluate(async h => {
    const res=await fetch(h);const b=await res.blob();
    return {bytes:b.size,type:b.type,header:Array.from(new Uint8Array(await b.slice(0,16).arrayBuffer()))};
  },href);
  if(details.bytes<1000)throw Error('Output too small: '+JSON.stringify(details));
  console.log('PASS RAVNEX MP4 EXPORT',details);
} catch (e) {
  console.error('Smoke test FAILED: ',e);
  console.error((await page.locator('body').innerText()).slice(-3500));
  await page.screenshot({path:'/tmp/ravnex-failure.png',fullPage:true}).catch(()=>{});
  process.exitCode=1;
} finally {
  await browser.close();
}
