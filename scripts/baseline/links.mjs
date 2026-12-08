// BL-R09 等：以指定买家登录买家站，打开给定页面，收集页面上的站内链接并逐个打开，确认没有死链（404 / 错误页）。
// 环境变量：BL_BASE（缺省 http://localhost:8000）、BL_MAILPIT（缺省 http://localhost:8025）、BL_EMAIL（买家邮箱，OTP 从 Mailpit 取）、
// BL_PAGES（逗号分隔的路径）、BL_DUMP（设了就打印所列页面的正文）。只检查同源链接，跳过登出、外部链接与锚点。退出码：0 全部可打开，1 有死链，2 登录失败。
import { chromium } from './pw.mjs';

const base = (process.env.BL_BASE || 'http://localhost:8000').replace(/\/$/, '');
const mailpit = (process.env.BL_MAILPIT || 'http://localhost:8025').replace(/\/$/, '');
const email = process.env.BL_EMAIL;
const pages = (process.env.BL_PAGES || '').split(',').map((s) => s.trim()).filter(Boolean);
const SKIP = /\/(logout|sign-?out)\b|^\/api\//i;

async function otp(since) {
  for (let i = 0; i < 30; i++) {
    const r = await fetch(`${mailpit}/api/v1/search?query=${encodeURIComponent(`to:"${email}"`)}&limit=20`);
    const msgs = (await r.json()).messages || [];
    for (const m of msgs) {
      const hit = /(\d{6})/.exec(m.Subject || '');
      if (hit && new Date(m.Created).getTime() >= since) return hit[1];
    }
    await new Promise((res) => setTimeout(res, 2000));
  }
  return null;
}

const browser = await chromium.launch();
const ctx = await browser.newContext({ userAgent: 'Mozilla/5.0 yuanyuan-baseline' });
const api = ctx.request;
await api.get(`${base}/api/buyer/v1/auth/providers`).catch(() => null);
const xsrf = async () => ((await ctx.cookies(base)).find((c) => c.name === 'XSRF-TOKEN') || {}).value || '';
const since = Date.now() - 5000;
const sent = await api.post(`${base}/api/buyer/v1/auth/otp/send`, { data: { email }, headers: { 'X-XSRF-TOKEN': await xsrf() } });
const challenge = sent.ok() ? (await sent.json()).challengeId : null;
const code = challenge ? await otp(since) : null;
const ver = code ? await api.post(`${base}/api/buyer/v1/auth/otp/verify`,
  { data: { challengeId: challenge, email, code }, headers: { 'X-XSRF-TOKEN': await xsrf() } }) : null;
if (!ver || !ver.ok()) {
  console.log(`FAIL 登录 ${email} send=${sent.status()} code=${code ? '有' : '无'} verify=${ver ? ver.status() : '-'}`);
  await browser.close();
  process.exit(2);
}

async function open(p) {
  const page = await ctx.newPage();
  let status = 0;
  try {
    const r = await page.goto(base + p, { waitUntil: 'networkidle', timeout: 45000 });
    status = r ? r.status() : 0;
  } catch { /* status 0 */ }
  const text = (await page.locator('main').innerText().catch(() => '')).trim();
  if (process.env.BL_DUMP && pages.includes(p)) console.log(text.replace(/\s*\n\s*/g, ' | ').slice(0, 600));
  const title = await page.title().catch(() => '');
  const broken = status === 0 || status >= 400 || /Application error|Unhandled Runtime Error|Internal Server Error/i.test(text)
    || /not found|404/i.test(title);
  return { page, status, broken, title, textLen: text.length };
}

let bad = 0;
const checked = new Map();
for (const p of pages) {
  const { page, status, broken, title, textLen } = await open(p);
  console.log(`${broken ? 'FAIL' : 'OK  '} 页面 ${p} status=${status} main=${textLen} title=${title}`);
  if (broken) bad++;
  const hrefs = await page.$$eval('a[href]', (as) => as.map((a) => a.getAttribute('href')));
  await page.close();
  const own = [...new Set(hrefs.filter((h) => h && h.startsWith('/') && !h.startsWith('//') && !h.startsWith('/#') && !SKIP.test(h))
    .map((h) => h.split('#')[0]))];
  for (const h of own) {
    if (checked.has(h)) continue;
    const r = await open(h);
    await r.page.close();
    checked.set(h, r);
    if (r.broken) bad++;
    console.log(`  ${r.broken ? 'FAIL' : 'ok  '} ${h} status=${r.status} title=${r.title}`);
  }
}
console.log(`共检查 ${pages.length} 个页面、${checked.size} 个站内链接，死链 ${bad}`);
await browser.close();
process.exit(bad ? 1 : 0);
