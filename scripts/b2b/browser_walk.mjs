#!/usr/bin/env node
// B2B 步 2 浏览器走查（Playwright，对本机站点与 dev 后台）：
//   买家：产品页加清单 → 清单页 → 询盘表单（带清单、带附件）提交 → 确认信登录 → 询盘详情；
//         已有报价的买家：登录链接 → 详情 → 下载报价 PDF；断转发容器后提交 → “改用邮件发送”出现。
//   后台：商机列表 / 详情 / 报价编辑 / 预览 PDF（弹窗是否被拦）/ 分派规则。
// 视口 1280 与 390，中英文；收集控制台错误、页面错误、请求失败与 4xx/5xx（预期的除外）。
//
// 用法：node scripts/b2b/browser_walk.mjs --quoted-run <b2b_flows 的运行号> --out docs/demos/b2b-step2/shots
// 环境：B2B_SITE / B2B_ADMIN / B2B_MAILPIT（缺省同 b2b_flows.py），PLAYWRIGHT_CORE（playwright-core 的 index.mjs 路径）
import { createHmac } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const arg = (k, d) => { const i = process.argv.indexOf(`--${k}`); return i > 0 ? process.argv[i + 1] : d; };
const SITE = (process.env.B2B_SITE || 'http://localhost:8788').replace(/\/$/, '');
const ADMIN = (process.env.B2B_ADMIN || 'http://localhost:8001').replace(/\/$/, '');
const MAILPIT = (process.env.B2B_MAILPIT || 'http://127.0.0.1:8025').replace(/\/$/, '');
const OUT = path.resolve(arg('out', 'docs/demos/b2b-step2/shots'));
const QUOTED_RUN = arg('quoted-run');
const REPORT = arg('report', path.join(OUT, '..', 'browser-walk.json'));
const FWD_SCRIPT = path.resolve(path.dirname(new URL(import.meta.url).pathname), 'run_local_site.sh');
const PW = process.env.PLAYWRIGHT_CORE || path.join(os.homedir(), 'works/voyageseek-wt/demo/node_modules/playwright-core/index.mjs');
const { chromium } = await import(PW);
const REUSE = arg('reuse');
const RUN = REUSE || Math.random().toString(16).slice(2, 8);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
fs.mkdirSync(OUT, { recursive: true });

const findings = [];
const consoleIssues = [];
const note = (stage, msg) => { findings.push({ stage, msg }); console.log(`[问题] ${stage}: ${msg}`); };
const ok = (msg) => console.log(`[通过] ${msg}`);

// ---------------------------------------------------------------- 工具

function secrets() {
  const dir = process.env.SHOP_SECRETS_DIR || path.join(os.homedir(), '.config/yuanyuan');
  const kv = {};
  for (const l of fs.readFileSync(path.join(dir, 'dev.secrets'), 'utf8').split('\n')) { const i = l.indexOf('='); if (i > 0) kv[l.slice(0, i).trim()] = l.slice(i + 1).trim().replace(/^['"]|['"]$/g, ''); }
  return { email: process.env.DEMO_ADMIN_EMAIL || kv.BOOTSTRAP_ADMIN_EMAIL || 'admin@example.test', password: process.env.DEMO_ADMIN_PASSWORD || kv.BOOTSTRAP_ADMIN_PASSWORD, totp: (process.env.DEMO_ADMIN_TOTP_SECRET || fs.readFileSync(path.join(dir, 'dev-admin-totp'), 'utf8')).trim() };
}
function totp(secret, at = Date.now()) {
  const A = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
  let bits = '';
  for (const c of secret.toUpperCase().replace(/[= ]/g, '')) bits += A.indexOf(c).toString(2).padStart(5, '0');
  const key = Buffer.from(bits.match(/.{8}/g).map((b) => parseInt(b, 2)));
  const ctr = Buffer.alloc(8); ctr.writeBigUInt64BE(BigInt(Math.floor(at / 30000)));
  const h = createHmac('sha1', key).update(ctr).digest();
  const o = h[19] & 0xf;
  return String(((h.readUInt32BE(o) & 0x7fffffff) % 1000000)).padStart(6, '0');
}
async function mailTo(email, subjectPart, timeoutMs = 90000, since = 0) {
  const t0 = Date.now();
  while (Date.now() - t0 < timeoutMs) {
    const q = encodeURIComponent(`to:"${email}"`);
    const list = (await (await fetch(`${MAILPIT}/api/v1/search?query=${q}&limit=50`)).json()).messages || [];
    const m = list.find((x) => (x.Subject || '').toLowerCase().includes(subjectPart.toLowerCase()) && Date.parse(x.Created) >= since);
    if (m) return (await (await fetch(`${MAILPIT}/api/v1/message/${m.ID}`)).json()).Text;
    await sleep(2000);
  }
  throw new Error(`没有收到 ${email} 的「${subjectPart}」邮件`);
}
const tokenOf = (text) => decodeURIComponent((text.match(/#t=([A-Za-z0-9_\-.~%]+)/) || [])[1] || '');

function demoFiles() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'b2b-walk-'));
  const pdf = path.join(dir, 'spec.pdf');
  fs.writeFileSync(pdf, '%PDF-1.4\n1 0 obj<</Type/Catalog>>endobj\ntrailer<</Root 1 0 R>>\n%%EOF\n');
  return { dir, pdf };
}

function watch(page, label, allowed = []) {
  const push = (kind, text) => { if (!allowed.some((re) => re.test(text))) consoleIssues.push({ label, kind, text: text.slice(0, 300) }); };
  page.on('console', (m) => { if (m.type() === 'error' || m.type() === 'warning') push(`console.${m.type()}`, `${m.text()} ${m.location().url || ''}`); });
  page.on('pageerror', (e) => push('pageerror', String(e)));
  page.on('requestfailed', (r) => push('requestfailed', `${r.method()} ${r.url()} ${r.failure()?.errorText}`));
  page.on('response', (r) => { if (r.status() >= 400 && !r.url().includes('/favicon')) push('http', `${r.status()} ${r.request().method()} ${r.url()}`); });
}

async function shot(page, name) {
  const f = path.join(OUT, `${name}.png`);
  await page.screenshot({ path: f });
  return f;
}
// 登录链接打开后先是“确认登录”页（防邮件客户端预取把一次性链接用掉），点按钮才真正登录
async function openLink(page, lang, token) {
  await page.goto(`${P(lang, '/account')}#t=${token}`);
  await page.waitForSelector('[data-account] button.button', { timeout: 10000 });
  await shot(page, `confirm-${lang}-${page.viewportSize().width}`);
  await page.click('[data-account] button.button');
}
const guard = async (stage, fn) => { try { await fn(); } catch (e) { note(stage, e.message.split('\n')[0]); } };

// ---------------------------------------------------------------- 买家

const VIEWPORTS = { d: { width: 1280, height: 800 }, m: { width: 390, height: 844 } };
const P = (lang, p) => (lang === 'zh' ? `/zh${p}` : p);

async function buyerFlow(browser, lang, vp) {
  const tag = `buyer-${lang}-${vp}`;
  const ctx = await browser.newContext({ viewport: VIEWPORTS[vp], locale: lang === 'zh' ? 'zh-CN' : 'en-US', baseURL: SITE });
  const page = await ctx.newPage();
  watch(page, tag);
  const who = { email: `demo-b2b-${RUN}-w${lang}${vp}@example.test`, company: `Walk Trading ${RUN} ${lang}${vp}`, name: `Walk Buyer ${lang}${vp}` };
  if (!REUSE) await guard(`${tag}/product`, async () => {
    await page.goto(P(lang, '/product-enamel-pin-set'));
    await page.waitForSelector('.product-info [data-inquiry-add]');
    await shot(page, `${tag}-1-product`);
    await page.click('.product-info [data-inquiry-add]');
    await page.goto(P(lang, '/product-pastel-gift-box'));
    await page.click('.product-info [data-inquiry-add]');
    ok(`${tag}: 两个商品加入清单`);
  });
  if (!REUSE) await guard(`${tag}/list`, async () => {
    await page.goto(P(lang, '/inquiry-list'));
    await page.waitForSelector('[data-inquiry-list] li, [data-inquiry-list] a', { timeout: 8000 });
    const n = await page.locator('[data-inquiry-list] li').count();
    if (n < 2) note(`${tag}/list`, `清单页只有 ${n} 项`);
    await shot(page, `${tag}-2-list`);
  });
  if (!REUSE) await guard(`${tag}/form`, async () => {
    await page.goto(P(lang, '/buyer-inquiry'));
    await page.waitForSelector('[data-inquiry-form]');
    await sleep(2500); // /config 读完、表单切到在线模式
    const online = await page.locator('[data-inquiry-form] input[type=file]').count();
    if (!online) note(`${tag}/form`, '表单没有附件框：没有切到在线提交模式（/config 未开启或读取失败）');
    await page.fill('[name=company]', who.company);
    await page.fill('[name=contact_name]', who.name);
    await page.fill('[name=email]', who.email);
    await page.fill('[name=phone]', '+1 555 0100');
    await page.selectOption('[name=inquiry_type]', 'WHOLESALE');
    await page.fill('[name=product_category]', lang === 'zh' ? '珐琅徽章、礼盒' : 'enamel pins, gift boxes');
    await page.fill('[name=quantity]', '500 pcs');
    await page.fill('[name=target_market]', 'United States');
    await page.fill('[name=message]', lang === 'zh' ? '走查：请报起订量与交期。' : 'Walkthrough: please quote MOQ and lead time.');
    if (online) await page.setInputFiles('[data-inquiry-form] input[type=file]', files.pdf);
    await page.check('[name=consent]');
    await shot(page, `${tag}-3-form`);
    const resp = page.waitForResponse((r) => r.url().includes('/api/b2b/v1/inquiries') && r.request().method() === 'POST', { timeout: 30000 });
    await page.click('[data-inquiry-form] [type=submit]');
    const r = await resp;
    if (r.status() !== 201) note(`${tag}/form`, `提交返回 ${r.status()} ${(await r.text()).slice(0, 120)}`);
    await page.waitForSelector('[data-inquiry-no]', { timeout: 15000 });
    who.no = (await page.textContent('[data-inquiry-no]')).trim();
    await shot(page, `${tag}-4-submitted`);
    ok(`${tag}: 询盘 ${who.no} 提交成功（清单带入、附件 ${online ? '1 个' : '无'}）`);
  });
  if (REUSE) {
    const q = encodeURIComponent(`to:"${who.email}"`);
    const m = ((await (await fetch(`${MAILPIT}/api/v1/search?query=${q}&limit=5`)).json()).messages || [])[0];
    who.no = (m?.Subject || '').match(/IQ[A-Z0-9]+/)?.[0];
  }
  await guard(`${tag}/account`, async () => {
    const text = await mailTo(who.email, who.no);
    await openLink(page, lang, tokenOf(text));
    await page.waitForSelector('.account-list, .account-bar', { timeout: 15000 });
    await sleep(800);
    await shot(page, `${tag}-5-account`);
    await page.locator('.account-list a').first().click();
    await page.waitForSelector('.account-facts', { timeout: 10000 });
    const lis = await page.locator('.saved-list li').count();
    if (lis < 2) note(`${tag}/account`, `详情里商品 ${lis} 个（应 2）`);
    await shot(page, `${tag}-6-detail`);
    ok(`${tag}: 确认链接登录，我的询盘与详情正常（商品 ${lis}）`);
  });
  await ctx.close();
}

async function quotedBuyerFlow(browser, lang, vp) {
  const tag = `quote-${lang}-${vp}`;
  const email = `demo-b2b-${QUOTED_RUN}-a@example.test`;
  const ctx = await browser.newContext({ viewport: VIEWPORTS[vp], locale: lang === 'zh' ? 'zh-CN' : 'en-US', baseURL: SITE, acceptDownloads: true });
  const page = await ctx.newPage();
  watch(page, tag);
  await guard(tag, async () => {
    await page.goto(P(lang, '/account'));
    await page.waitForSelector('form.account-form', { timeout: 15000 });
    await shot(page, `${tag}-1-signin`);
    await page.fill('form.account-form [name=email]', email);
    const before = Date.now() - 5000;
    await page.click('form.account-form [type=submit]');
    await page.waitForSelector('[role=status], .account-notice, h2', { timeout: 10000 });
    await sleep(500);
    await shot(page, `${tag}-2-link-sent`);
    const text = await mailTo(email, lang === 'zh' ? '登录链接' : 'sign-in link', 60000, before);
    await openLink(page, lang, tokenOf(text));
    await page.waitForSelector('.account-list', { timeout: 15000 });
    await shot(page, `${tag}-3-list`);
    await page.locator('.account-list a').first().click();
    await page.waitForSelector('.account-quotes', { timeout: 10000 });
    await shot(page, `${tag}-4-detail-quote`);
    const dl = page.waitForEvent('download', { timeout: 20000 }).catch(() => null);
    const pdfResp = page.waitForResponse((r) => /\/me\/quotes\/.+\/pdf/.test(r.url()), { timeout: 20000 }).catch(() => null);
    await page.locator('.account-quotes button').first().click();
    const [d, r] = await Promise.all([dl, pdfResp]);
    if (!r || r.status() !== 200) note(tag, `报价 PDF 请求 ${r ? r.status() : '没有发出'}`);
    else if (!d) note(tag, '报价 PDF 响应 200 但浏览器没有触发下载');
    else {
      const body = fs.readFileSync(await d.path());
      if (!body.subarray(0, 4).equals(Buffer.from('%PDF'))) note(tag, `下载的不是 PDF：${body.length} 字节`);
      else ok(`${tag}: 报价 PDF 下载 ${body.length} 字节，文件名 ${d.suggestedFilename()}`);
    }
    await sleep(500);
    await shot(page, `${tag}-5-downloaded`);
  });
  await ctx.close();
}

async function fallbackFlow(browser, lang, vp) {
  const tag = `down-${lang}-${vp}`;
  const ctx = await browser.newContext({ viewport: VIEWPORTS[vp], locale: lang === 'zh' ? 'zh-CN' : 'en-US', baseURL: SITE });
  const page = await ctx.newPage();
  // 断后端时预期的 502 与对应的控制台资源错误不算问题
  watch(page, tag, [/50[234]/, /Failed to load resource/, /B2B_API_UNAVAILABLE/]);
  await guard(tag, async () => {
    await page.goto(P(lang, '/product-enamel-pin-set'));
    await page.click('.product-info [data-inquiry-add]');
    await page.goto(P(lang, '/buyer-inquiry'));
    await page.waitForSelector('[data-inquiry-form]');
    await sleep(2500);
    const who = { email: `demo-b2b-${RUN}-x${lang}${vp}@example.test` };
    await page.fill('[name=company]', `Walk Down ${RUN}`);
    await page.fill('[name=contact_name]', 'Walk Down');
    await page.fill('[name=email]', who.email);
    await page.selectOption('[name=inquiry_type]', 'WHOLESALE');
    await page.fill('[name=product_category]', 'pins');
    await page.fill('[name=target_market]', 'US');
    await page.fill('[name=message]', 'Backend down walkthrough.');
    await page.check('[name=consent]');
    execFileSync('docker', ['stop', 'b2b-fwd'], { stdio: 'ignore' });
    try {
      await page.click('[data-inquiry-form] [type=submit]');
      await page.waitForSelector('[data-form-error]:not([hidden])', { timeout: 40000 });
      await sleep(500);
      const emailBtn = page.getByRole('button', { name: lang === 'zh' ? '改用邮件发送' : 'Send by email instead' });
      const emailLink = page.getByRole('link', { name: lang === 'zh' ? '改用邮件发送' : 'Send by email instead' });
      const n = (await emailBtn.count()) + (await emailLink.count());
      if (!n) note(tag, '断后端后提交，没有出现“改用邮件发送”');
      else ok(`${tag}: 断后端后出现“改用邮件发送”`);
      await shot(page, `${tag}-1-fallback`);
    } finally {
      execFileSync(FWD_SCRIPT, ['fwd-start'], { stdio: 'ignore' });
    }
  });
  await ctx.close();
}

// ---------------------------------------------------------------- 后台

let adminState = null;
async function adminLogin(browser) {
  const ctx = await browser.newContext({ baseURL: ADMIN });
  const api = ctx.request;
  const xsrf = async () => (await ctx.cookies(ADMIN)).find((c) => c.name === 'XSRF-TOKEN')?.value || '';
  const s = secrets();
  await api.get(`${ADMIN}/api/admin/v1/session`);
  const login = async () => api.post(`${ADMIN}/api/admin/v1/auth/login`, { data: { email: s.email, password: s.password, totp: totp(s.totp) }, headers: { 'X-XSRF-TOKEN': await xsrf() } });
  let r = await login();
  if (r.status() === 401) { await sleep(31000); r = await login(); }
  if (!r.ok()) throw new Error(`后台登录 ${r.status()}`);
  adminState = await ctx.storageState();
  await ctx.close();
}

async function adminFlow(browser, vp) {
  const tag = `admin-${vp}`;
  const ctx = await browser.newContext({ viewport: VIEWPORTS[vp], baseURL: ADMIN, locale: 'zh-CN', storageState: adminState });
  const page = await ctx.newPage();
  watch(page, tag, [/quotes\/.+\/pdf net::ERR_ABORTED/]);
  const api = ctx.request;
  const xsrf = async () => (await ctx.cookies(ADMIN)).find((c) => c.name === 'XSRF-TOKEN')?.value || '';
  const company = `Demo Trading ${QUOTED_RUN} A`;
  let oppNo = null;
  await guard(`${tag}/list`, async () => {
    await page.goto('/b2b/opportunities');
    await page.waitForSelector('table, .ant-table', { timeout: 20000 });
    await sleep(1200);
    await shot(page, `${tag}-1-opportunities`);
    const items = await (await api.get(`${ADMIN}/api/admin/v1/b2b/opportunities?keyword=${encodeURIComponent(company)}`)).json();
    oppNo = items.items?.[0]?.opportunityNo;
    if (!oppNo) throw new Error('找不到演示商机');
  });
  await guard(`${tag}/detail`, async () => {
    await page.goto(`/b2b/opportunities/${oppNo}`);
    await page.waitForSelector('.ant-descriptions, .ant-card', { timeout: 20000 });
    await sleep(1500);
    await shot(page, `${tag}-2-detail`);
  });
  await guard(`${tag}/quote-editor`, async () => {
    // 已发送的报价只读；建一份新版本草稿让编辑页有内容
    const qs = await (await api.get(`${ADMIN}/api/admin/v1/b2b/opportunities/${oppNo}/quotes`)).json();
    if (!qs.some((q) => q.editable)) {
      const valid = new Date(Date.now() + 30 * 86400000).toISOString().slice(0, 10);
      const r = await api.post(`${ADMIN}/api/admin/v1/b2b/opportunities/${oppNo}/quotes`, { headers: { 'X-XSRF-TOKEN': await xsrf(), 'Idempotency-Key': `walk${RUN}${vp}` }, data: { currency: 'USD', tradeTerms: 'FOB Ningbo', validUntil: valid, leadTime: '25 days', paymentTerms: '30/70', remark: 'walk', lines: [{ title: 'Enamel pin set (walk)', quantity: 800, unit: 'pcs', unitPrice: '1.1000' }] } });
      if (!r.ok()) throw new Error(`建草稿 ${r.status()}`);
    }
    await page.goto(`/b2b/opportunities/${oppNo}`);
    await page.waitForSelector('.ant-table', { timeout: 20000 });
    await page.getByRole('button', { name: /^(编辑|查看) / }).first().click();
    await page.waitForSelector('.ant-drawer-open, .ant-drawer-content', { timeout: 10000 });
    await sleep(1200);
    await shot(page, `${tag}-3-quote-editor`);
    const popup = page.waitForEvent('popup', { timeout: 8000 }).catch(() => null);
    const pdfResp = page.waitForResponse((r) => /quotes\/.+\/pdf/.test(r.url()), { timeout: 15000 }).catch(() => null);
    const btn = page.locator('.ant-drawer-footer').getByRole('button', { name: '预览 PDF' });
    if (await btn.isEnabled()) await btn.click(); else note(`${tag}/quote-editor`, '“预览 PDF”按钮不可点');
    const [p, r] = await Promise.all([popup, pdfResp]);
    if (!p) note(`${tag}/pdf`, '预览 PDF 没有弹出新窗口（被拦或没触发）');
    else ok(`${tag}: 预览 PDF 弹出新窗口（未被拦），地址 ${p.url().slice(0, 80)}`);
    if (!r || r.status() !== 200) note(`${tag}/pdf`, `PDF 请求 ${r ? r.status() : '没有发出'}`);
    else ok(`${tag}: PDF 响应 200 ${r.headers()['content-type']}`);
    await sleep(1500);
    if (p) await p.close().catch(() => {});
  });
  await guard(`${tag}/rules`, async () => {
    await page.goto('/b2b/assign-rules');
    await page.waitForSelector('.ant-table', { timeout: 20000 });
    await sleep(800);
    await shot(page, `${tag}-4-assign-rules`);
  });
  await ctx.close();
}

// ---------------------------------------------------------------- 主流程

const files = demoFiles();
const browser = await chromium.launch();
try {
  const only = arg('only') ? arg('only').split(',') : ['buyer', 'quote', 'down', 'admin'];
  if (only.includes('buyer')) for (const [lang, vp] of [['en', 'd'], ['zh', 'm'], ['zh', 'd'], ['en', 'm']]) await buyerFlow(browser, lang, vp);
  if (QUOTED_RUN && only.includes('quote')) { await quotedBuyerFlow(browser, 'en', 'd'); await sleep(62000); /* 同一买家登录链接 60 秒冷却 */ await quotedBuyerFlow(browser, 'zh', 'm'); }
  if (only.includes('down')) { await fallbackFlow(browser, 'en', 'd'); await fallbackFlow(browser, 'zh', 'm'); }
  if (QUOTED_RUN && only.includes('admin')) { await guard('admin/login', () => adminLogin(browser)); await adminFlow(browser, 'd'); await adminFlow(browser, 'm'); }
} finally {
  await browser.close();
  fs.rmSync(files.dir, { recursive: true, force: true });
  try { execFileSync(FWD_SCRIPT, ['fwd-start'], { stdio: 'ignore' }); } catch { /* 已在运行 */ }
}
fs.writeFileSync(REPORT, JSON.stringify({ run: RUN, findings, consoleIssues }, null, 2));
console.log(`\n问题 ${findings.length} 条；控制台 / 页面 / 请求问题 ${consoleIssues.length} 条（${REPORT}）`);
for (const c of consoleIssues) console.log(`  ${c.label} ${c.kind} ${c.text}`);
process.exit(findings.length || consoleIssues.length ? 1 : 0);
