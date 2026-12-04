// BL-D04：无头浏览器打开买家站主要页面，确认有内容、没有 Next.js 错误页。环境变量：BL_BASE、BL_FAMILY、BL_QUERY
import { chromium } from './pw.mjs';
const base = process.env.BL_BASE || 'http://localhost:8000';
const pages = [
  ['首页', '/'],
  ['搜索', `/search?q=${encodeURIComponent(process.env.BL_QUERY || 'mug')}`],
  ['商品详情', process.env.BL_FAMILY ? `/p/item-${process.env.BL_FAMILY}` : null],
  ['购物车', '/cart'],
  ['帮助中心', '/help'],
  ['配送政策', '/policies/shipping'],
  ['登录', '/login'],
].filter(([, p]) => p);
const b = await chromium.launch();
const ctx = await b.newContext({ userAgent: 'Mozilla/5.0 yuanyuan-baseline' });
let bad = 0;
for (const [name, p] of pages) {
  const page = await ctx.newPage();
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e).slice(0, 120)));
  let status = 0;
  try {
    const r = await page.goto(base + p, { waitUntil: 'networkidle', timeout: 45000 });
    status = r ? r.status() : 0;
  } catch (e) { errors.push(String(e).slice(0, 120)); }
  const text = (await page.locator('body').innerText().catch(() => '')).trim();
  const broken = /Application error|Unhandled Runtime Error|Internal Server Error/i.test(text);
  const ok = status > 0 && status < 400 && text.length > 80 && !broken;
  if (!ok) bad++;
  console.log(`${ok ? 'OK  ' : 'FAIL'} ${name} ${p} status=${status} text=${text.length}${broken ? ' [错误页]' : ''}${errors.length ? ' errors=' + errors.join(' / ') : ''}`);
  await page.close();
}
await b.close();
process.exit(bad ? 1 : 0);
