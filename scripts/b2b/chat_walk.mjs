#!/usr/bin/env node
// B2B 步 3 浏览器走查（Playwright，对本机站点与 dev 后台）：站点聊天组件与后台坐席台一起点一遍。
//   买家（站点）：打开 → 留言（没有坐席）→ 联系卡 → 坐席上线后再发 → 排队 → 坐席接起 → 双向收发 → 收起与未读 →
//                 断网与恢复 → 转交后的接待人 → 结束 → 清除此设备上的对话。1280 与 390，中英文各一遍。
//   后台（坐席台）：上线、队列、接起、收发、转交、结束、历史、设置页；商机详情“查看原始对话”。
// 收集控制台错误 / 警告、页面错误、请求失败、4xx / 5xx、CSP 违规；断网窗口里的预期项单独记，不算问题。
// 脚本自己打开 chat.enabled / b2b.inquiry / b2b.account（结束恢复），建一个临时演示坐席（结束停用）；不动风控配置。
//
// --ai：步 4 走查（AI 气泡、正在输入、引用链接、免责声明、转人工、后台总结与译文、报表页、知识库水位、商机时间线总结），
//        额外打开 agent.ai、chat.ai、chat.translate（agent.suggest-only 若开着先关），结束全部恢复原值。
// 用法：node scripts/b2b/chat_walk.mjs --out docs/demos/b2b-step3/shots [--only en-d,zh-m] [--ai]
// 环境：B2B_SITE / B2B_ADMIN / B2B_MAILPIT（缺省同 b2b_flows.py），PLAYWRIGHT_CORE（playwright-core 的 index.mjs 路径）
import { createHmac, randomBytes } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const arg = (k, d) => { const i = process.argv.indexOf(`--${k}`); return i > 0 ? process.argv[i + 1] : d; };
const SITE = (process.env.B2B_SITE || 'http://localhost:8788').replace(/\/$/, '');
const ADMIN = (process.env.B2B_ADMIN || 'http://localhost:8001').replace(/\/$/, '');
const OUT = path.resolve(arg('out', 'docs/demos/b2b-step3/shots'));
const REPORT = arg('report', path.join(OUT, '..', 'chat-walk.json'));
const FWD_SCRIPT = path.resolve(path.dirname(new URL(import.meta.url).pathname), 'run_local_site.sh');
const PW = process.env.PLAYWRIGHT_CORE || path.join(os.homedir(), 'works/voyageseek-wt/demo/node_modules/playwright-core/index.mjs');
const { chromium } = await import(PW);
const RUN = randomBytes(3).toString('hex');
const AI = process.argv.includes('--ai'); // 步 4：AI 接待（dev 走 claude-mock）
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
fs.mkdirSync(OUT, { recursive: true });
// 预发验收（用户 2026-11-26：验证期间预览站与官网可指向 staging）：--target staging 且后台是 staging 后台（vs 的 9001）时放行站点地址
const STAGING = process.argv.includes('--target=staging') || process.argv.join(' ').includes('--target staging');
const stagingAdmin = /^https?:\/\/(vs\.lykoi-qilin\.ts\.net|localhost|127\.0\.0\.1):9001$/.test(ADMIN);
// 经 Cloudflare 时无头浏览器的 HeadlessChrome 标识会被边缘拦（403 / 1010），买家页换成普通 Chrome 标识；dev 不变
const BUYER_UA = STAGING ? { userAgent: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36' } : {};
if (STAGING && !stagingAdmin) { console.error('拒绝运行：--target staging 要求后台是 staging 后台（:9001）'); process.exit(2); }
if (!STAGING && /voyageseek(llc)?\.com|pages\.dev/.test(SITE + ADMIN)) { console.error('拒绝运行：只对本机 dev（预发验收用 --target staging）'); process.exit(2); }

const findings = [];
const issues = [];
const expected = [];
const note = (stage, msg) => { findings.push({ stage, msg }); console.log(`[问题] ${stage}: ${msg}`); };
const ok = (msg) => console.log(`[通过] ${msg}`);
let failShot = null; // 出问题时给当前买家页留一张图（排查用，--keep-fail-shots 才保留）
const guard = async (stage, fn) => {
  try { await fn(); } catch (e) {
    note(stage, String(e.message).split('\n')[0]);
    if (failShot) await failShot.screenshot({ path: path.join(OUT, `_fail-${stage.replace(/\W+/g, '-')}.jpg`), type: 'jpeg', quality: 50 }).catch(() => {});
  }
};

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

let offlineWindow = false;
function watch(page, label) {
  // 离开页面、关闭窗口时浏览器会中止还开着的事件流：不是问题，单独记
  const push = (kind, text) => { (offlineWindow || (kind === 'requestfailed' && /\/events\?.*ERR_ABORTED/.test(text)) ? expected : issues).push({ label, kind, text: text.slice(0, 300) }); };
  page.on('console', (m) => { if (m.type() === 'error' || m.type() === 'warning') push(`console.${m.type()}`, `${m.text()} ${m.location().url || ''}`); });
  page.on('pageerror', (e) => push('pageerror', String(e)));
  page.on('requestfailed', (r) => push('requestfailed', `${r.method()} ${r.url()} ${r.failure()?.errorText}`));
  page.on('response', (r) => { if (r.status() >= 400 && !r.url().includes('/favicon')) push('http', `${r.status()} ${r.request().method()} ${r.url()}`); });
  page.on('domcontentloaded', () => page.evaluate(() => { document.addEventListener('securitypolicyviolation', (e) => console.error(`CSP violation: ${e.violatedDirective} ${e.blockedURI}`)); }).catch(() => {}));
}
// 截图用 JPEG（总量要小）；买家桌面窗口只截聊天面板，手机宽度整屏
async function shot(page, name, clip) { await page.screenshot({ path: path.join(OUT, `${name}.jpg`), type: 'jpeg', quality: 55, ...(clip ? { clip } : {}) }); }
const KEY_SHOTS = new Set(['1-ai-open', '2-typing', '3-answer', '4a-leave-contact', '4-pricing-card', '5-handoff', '2-open-no-agent', '4-contact-card', '7-human', '8-agent-reply', '9-unread', '11-offline', '14-closed', '17-handoff']);
async function bshot(page, tag, name, first, wide = false) {
  if (!first && !KEY_SHOTS.has(name)) return;
  let clip;
  if (!wide && page.viewportSize().width >= 1000) {
    const box = await page.locator('.convo-panel:not([hidden])').first().boundingBox().catch(() => null);
    if (box) clip = { x: Math.max(0, box.x - 8), y: Math.max(0, box.y - 8), width: box.width + 16, height: box.height + 16 };
  }
  await shot(page, `chat-${tag}-${name}`, clip);
}

// ---------------------------------------------------------------- 后台接口（带 Cookie 与 XSRF 的 request 上下文）

async function apiLogin(browser, email, password, totpSecret, { enroll = false } = {}) {
  const ctx = await browser.newContext({ baseURL: ADMIN });
  const xsrf = async () => (await ctx.cookies(ADMIN)).find((c) => c.name === 'XSRF-TOKEN')?.value || '';
  const call = async (method, url, data, idem = false) => {
    const headers = { 'X-XSRF-TOKEN': await xsrf() };
    if (idem) headers['Idempotency-Key'] = randomBytes(12).toString('hex');
    const r = await ctx.request.fetch(`${ADMIN}${url}`, { method, headers, data, failOnStatusCode: false });
    let json = null; try { json = await r.json(); } catch { /* 没有正文 */ }
    return { status: r.status(), json };
  };
  // 主管理员会话与 b2b_flows.py 共用（~/.cache/shop-b2b/admin-session.json）：同邮箱登录 15 分钟 10 次，多轮不共用会撞限流
  const sessionFile = process.env.B2B_ADMIN_SESSION || path.join(os.homedir(), '.cache/shop-b2b/admin-session.json');
  if (!enroll) {
    try {
      const saved = JSON.parse(fs.readFileSync(sessionFile, 'utf8'));
      if (saved.base === ADMIN && saved.cookies?.length) {
        await ctx.addCookies(saved.cookies.map((c) => ({ name: c.name, value: c.value, url: ADMIN })));
        const chk = await ctx.request.get(`${ADMIN}/api/admin/v1/session`, { failOnStatusCode: false });
        if (chk.status() === 200) return { ctx, call };
        await ctx.clearCookies();
      }
    } catch { /* 没有或坏了：重新登录 */ }
  }
  await ctx.request.get(`${ADMIN}/api/admin/v1/session`);
  if (!enroll) {
    let r = await call('POST', '/api/admin/v1/auth/login', { email, password, totp: totp(totpSecret) });
    if (r.status === 401) { await sleep(31000); r = await call('POST', '/api/admin/v1/auth/login', { email, password, totp: totp(totpSecret) }); }
    if (r.status >= 300) throw new Error(`后台登录 ${r.status} ${r.json?.code || ''}`);
    try {
      fs.mkdirSync(path.dirname(sessionFile), { recursive: true });
      fs.writeFileSync(sessionFile, JSON.stringify({ base: ADMIN, cookies: (await ctx.cookies(ADMIN)).map((c) => ({ name: c.name, value: c.value })) }), { mode: 0o600 });
    } catch { /* 存不了就算了 */ }
  } else {
    const first = await call('POST', '/api/admin/v1/auth/login', { email, password });
    if (first.json?.status !== 'MFA_ENROLL_REQUIRED') throw new Error(`演示坐席首次登录：${first.status} ${first.json?.code || first.json?.status}`);
    const e = await call('POST', '/api/admin/v1/auth/mfa/enroll', { enrollToken: first.json.enrollToken, totp: totp(first.json.totpSecret) });
    if (e.status >= 300) throw new Error(`演示坐席绑定 TOTP：${e.status}`);
    const s = await call('GET', '/api/admin/v1/session');
    if (s.json?.mustChangePassword) {
      const p = await call('POST', '/api/admin/v1/auth/password', { currentPassword: password, newPassword: `Walk-${randomBytes(12).toString('base64url')}` });
      if (p.status >= 300) throw new Error(`演示坐席改密码：${p.status}`);
    }
  }
  return { ctx, call };
}

// ---------------------------------------------------------------- 买家流程

const VIEWPORTS = { d: { width: 1280, height: 800 }, m: { width: 390, height: 844 } };
const P = (lang, p) => (lang === 'zh' ? `/zh${p}` : p);
let ipSeq = 100 + (parseInt(RUN, 16) % 100);
const nextIp = () => `203.0.113.${(ipSeq++ % 240) + 10}`;

const openPanel = async (page) => {
  if (await page.locator('.convo-panel:not([hidden])').count()) return;
  await page.locator('.convo-launcher:visible, .mobile-product-bar .convo-entry:visible').first().click();
  await page.waitForSelector('.convo-panel:not([hidden])');
};
const say = async (page, text) => { await page.fill('.convo-input', text); await page.click('.convo-send'); };
const logHas = (page, text, timeout = 20000) => page.waitForFunction((t) => Array.from(document.querySelectorAll('.convo-log .convo-text')).some((e) => e.textContent === t), text, { timeout });
// antd 会在两个汉字的按钮文字中间补一个空格（“接 起”）：按钮名字按“字间可有空白”匹配
const btn = (page, text) => page.getByRole('button', { name: new RegExp(`^${text.split('').join('\\s*')}$`) });
const adminLogHas = (page, text, timeout = 20000) => page.waitForFunction((t) => Array.from(document.querySelectorAll('[role=log] *')).some((e) => e.children.length === 0 && e.textContent === t), text, { timeout });

async function newestSession(admin, page) {
  // 有买家页时按该页的当前会话查（经 Cloudflare 时延更大、staging 会话多，“最新一个”常是别人的）；等首条消息落地（不再是 NEW），最多 15 秒
  if (page) {
    // 组件在首条消息时才建会话（先取人机令牌），经 Cloudflare 比本机慢：等当前会话出现，最多 20 秒
    let cur = null;
    for (let i = 0; i < 40 && !cur?.id; i++) {
      cur = await page.evaluate(async () => { const r = await fetch('/api/b2b/v1/chat/sessions/current'); return r.status === 200 ? r.json() : null; }).catch(() => null);
      if (!cur?.id) await sleep(500);
    }
    if (cur?.id) {
      for (let i = 0; i < 30; i++) {
        const r = await admin.call('GET', `/api/admin/v1/chat/sessions/${cur.id}`);
        const s = r.json?.session;
        if (s && s.status !== 'NEW') return { ...s, id: s.id ?? cur.id };
        await sleep(500);
      }
      const r = await admin.call('GET', `/api/admin/v1/chat/sessions/${cur.id}`);
      if (r.json?.session) return { ...r.json.session, id: r.json.session.id ?? cur.id };
    }
  }
  const r = await admin.call('GET', '/api/admin/v1/chat/sessions?size=1');
  return r.json?.items?.[0];
}

async function setPresenceUi(adminPage, status) {
  await adminPage.reload();
  await adminPage.waitForSelector('[aria-label="接待状态"]', { timeout: 20000 });
  const sel = adminPage.locator('.ant-select').filter({ has: adminPage.locator('[aria-label="接待状态"]') });
  const current = (await sel.innerText()).trim();
  if (current === status) return;
  await sel.click();
  await adminPage.locator('.ant-select-item-option', { hasText: new RegExp(`^${status}$`) }).click();
  await sleep(600);
}

async function chatFlow(browser, admin, adminPage, agent2, lang, vp, first, state) {
  const tag = `${lang}-${vp}`;
  const ip = nextIp();
  const ctx = await browser.newContext({ viewport: VIEWPORTS[vp], locale: lang === 'zh' ? 'zh-CN' : 'en-US', baseURL: SITE, ...BUYER_UA });
  // 经 Cloudflare（staging）时客户端不能带 CF-Connecting-IP（边缘拒绝，错误 1000），来源 IP 由边缘写入
  if (!STAGING) await ctx.route('**/api/b2b/v1/**', (route) => route.continue({ headers: { ...route.request().headers(), 'cf-connecting-ip': ip } }));
  const page = await ctx.newPage();
  watch(page, `buyer-${tag}`);
  failShot = page;
  const who = { company: `Walk Chat ${RUN} ${tag}`, name: `Walk Chat ${tag}`, email: `demo-b2b-${RUN}-chat${lang}${vp}@example.test` };
  const sid = {};
  await admin.call('PUT', '/api/admin/v1/chat/presence', { status: 'OFFLINE' });

  await guard(`${tag}/launcher`, async () => {
    await page.goto(P(lang, '/product-enamel-pin-set'));
    await page.waitForSelector('body.has-chat-launcher', { timeout: 20000 });
    await page.waitForSelector('.convo-launcher, .mobile-product-bar .convo-entry', { state: 'attached', timeout: 20000 });
    await bshot(page, tag, '1-launcher', first, true);
    await openPanel(page);
    await sleep(500);
    await bshot(page, tag, '2-open-no-agent', first);
    ok(`${tag}: 聊天入口与面板（没有坐席：留言模式）`);
  });
  const m1 = lang === 'zh' ? `走查 ${RUN}：想了解珐琅徽章的起订量` : `Walkthrough ${RUN}: what is the MOQ for the enamel pins?`;
  await guard(`${tag}/message`, async () => {
    await say(page, m1);
    await logHas(page, m1);
    await sleep(1500);
    await bshot(page, tag, '3-message-saved', first);
    const s = await newestSession(admin, page);
    sid.id = s?.id; state.sessions.push(s?.id);
    if (s?.status !== 'MESSAGE_ONLY') note(`${tag}/message`, `没有坐席时会话应是 MESSAGE_ONLY：${s?.status}`);
  });
  await guard(`${tag}/card`, async () => {
    await page.waitForSelector('.convo-card', { timeout: 15000 });
    await sleep(300);
    await bshot(page, tag, '4-contact-card', first);
    await page.fill('.convo-card [name=company]', who.company);
    await page.fill('.convo-card [name=contact_name]', who.name);
    await page.fill('.convo-card [name=email]', who.email);
    await page.fill('.convo-card [name=target_market]', 'United States');
    await page.check('.convo-card [name=consent]');
    const resp = page.waitForResponse((r) => /\/chat\/sessions\/.+\/contact/.test(r.url()) && r.request().method() === 'POST', { timeout: 30000 });
    await page.locator('.convo-card [type=submit]').click();
    const r = await resp;
    if (r.status() !== 201) note(`${tag}/card`, `联系卡提交返回 ${r.status()} ${(await r.text()).slice(0, 120)}`);
    await sleep(1200);
    await bshot(page, tag, '5-card-done', first);
    if (first) state.oppCompany = who.company;
    ok(`${tag}: 联系卡提交 ${r.status()}`);
  });

  // 坐席上线（后台页面里点），买家再发一条 → 排队
  await guard(`${tag}/online`, async () => {
    if (first) { await adminPage.goto('/chat/desk'); await adminPage.waitForSelector('[aria-label="接待状态"]', { timeout: 20000 }); await sleep(800); await shot(adminPage, `chat-admin-1-desk-offline`); }
    await setPresenceUi(adminPage, '在线');
    const st = await admin.call('GET', '/api/admin/v1/chat/agents');
    if (!(st.json || []).some((a) => a.status === 'ONLINE')) note(`${tag}/online`, '后台点“在线”后 /agents 里没有在线坐席');
  });
  const m2 = lang === 'zh' ? '请问可以转人工吗？' : 'Can I talk to a person, please?';
  await guard(`${tag}/waiting`, async () => {
    const person = page.locator('.convo-person:visible, .convo-chip:visible').filter({ hasText: /转人工|person/i });
    if (await person.count()) { await person.first().click(); ok(`${tag}: 点了“转人工”`); } else { await say(page, m2); await logHas(page, m2); }
    await sleep(1500);
    await bshot(page, tag, '6-waiting', first);
    const s = await newestSession(admin, page);
    if (s?.status !== 'WAITING_HUMAN') note(`${tag}/waiting`, `坐席在线时应排队：${s?.status}`);
  });

  // 后台：看队列、接起、收发
  await guard(`${tag}/accept`, async () => {
    await adminPage.goto(`/chat/desk?session=${sid.id}`);
    await adminPage.waitForSelector('[role=log]', { timeout: 20000 });
    await sleep(1200);
    if (first) await shot(adminPage, `chat-admin-2-desk-waiting`);
    await btn(adminPage, '接起').click();
    await btn(adminPage, '发送').waitFor({ timeout: 15000 });
    await sleep(800);
    await page.waitForFunction(() => /team|业务团队/i.test(document.querySelector('.convo-status')?.textContent || ''), null, { timeout: 15000 }).catch(() => {});
    await bshot(page, tag, '7-human', first);
    if (first) await shot(adminPage, `chat-admin-3-accepted`);
  });
  const a1 = lang === 'zh' ? `您好，我是业务员，起订量 500 件起 ${RUN}` : `Hello, this is sales. MOQ is 500 pcs ${RUN}`;
  const b1 = lang === 'zh' ? '好的，交期多久？' : 'Thanks. And the lead time?';
  await guard(`${tag}/exchange`, async () => {
    await adminPage.getByLabel('回复').fill(a1);
    await btn(adminPage, '发送').click();
    await logHas(page, a1);
    await sleep(500);
    await bshot(page, tag, '8-agent-reply', first);
    await say(page, b1);
    await adminLogHas(adminPage, b1);
    await sleep(400);
    if (first || vp === 'm') await shot(adminPage, `chat-admin-4-conversation-${vp}`);
    ok(`${tag}: 坐席与买家双向收发`);
  });

  // 收起 → 坐席发 → 未读角标 → 重开
  await guard(`${tag}/minimize`, async () => {
    await page.locator('.convo-minimize[aria-label="Minimize chat"], .convo-minimize[aria-label="收起对话"]').click();
    await page.waitForSelector('.convo-panel', { state: 'hidden', timeout: 5000 });
    const a2 = lang === 'zh' ? `收起期间的消息 ${RUN}` : `While minimized ${RUN}`;
    await adminPage.getByLabel('回复').fill(a2);
    await btn(adminPage, '发送').click();
    const tBadge = Date.now();
    await page.locator('.convo-badge:visible').first().waitFor({ timeout: 90000 });
    state.badgeSeconds = Math.round((Date.now() - tBadge) / 1000);
    if (state.badgeSeconds > 25) note(`${tag}/minimize`, `收起后坐席发消息，未读角标 ${state.badgeSeconds}s 才出现（组件每 20 秒查一次 /current）`);
    await bshot(page, tag, '9-unread', first);
    await openPanel(page);
    await logHas(page, a2);
    await sleep(300);
    await bshot(page, tag, '10-reopened', first);
    ok(`${tag}: 收起 → 未读角标 → 重开后消息可见`);
  });

  // 断网：收不到；恢复后补齐
  await guard(`${tag}/offline`, async () => {
    // 断网：浏览器离线（新请求失败、触发 online 事件）+ 停转发容器（已开着的事件流被掐断；Playwright 的离线模拟掐不断已建立的流）
    offlineWindow = true;
    await ctx.setOffline(true);
    try { execFileSync('docker', ['stop', 'b2b-fwd'], { stdio: 'ignore' }); } catch { /* 已停 */ }
    const a3 = lang === 'zh' ? `断网期间坐席发的 ${RUN}` : `Sent while you were offline ${RUN}`;
    await adminPage.getByLabel('回复').fill(a3);
    await btn(adminPage, '发送').click();
    await sleep(3000);
    const seen = await page.evaluate((t) => Array.from(document.querySelectorAll('.convo-log .convo-text')).some((e) => e.textContent === t), a3);
    if (seen) note(`${tag}/offline`, '断网时不该收到消息');
    await page.waitForFunction(() => /Connection lost|连接已断开|Not sent|未发送/.test(document.body.innerText), null, { timeout: 15000 }).catch(() => note(`${tag}/offline`, '断网后面板没有给出“连接已断开”提示'));
    // 断网时买家发消息：未发送、可重发
    const b3 = lang === 'zh' ? `断网时买家发的 ${RUN}` : `Buyer typed offline ${RUN}`;
    await say(page, b3);
    await sleep(1500);
    await bshot(page, tag, '11-offline', first);
    await ctx.setOffline(false);
    execFileSync(FWD_SCRIPT, ['fwd-start'], { stdio: 'ignore' });
    await logHas(page, a3, 60000);
    const resend = page.locator('.convo-log button', { hasText: /重新发送|Send again/ });
    if (await resend.count()) await resend.first().click();
    await logHas(page, b3, 30000);
    await adminLogHas(adminPage, b3, 30000);
    await sleep(500);
    await bshot(page, tag, '12-recovered', first);
    ok(`${tag}: 断网 → 恢复后补收坐席消息，未发出的买家消息重发成功`);
  });
  offlineWindow = false;
  await ctx.setOffline(false);
  try { execFileSync(FWD_SCRIPT, ['fwd-start'], { stdio: 'ignore' }); } catch { /* 已在运行 */ }

  // 转交（只做第一轮桌面，另有演示坐席在线）→ 买家看到新接待人；其余结束会话
  if (first) {
    await guard(`${tag}/transfer`, async () => {
      await agent2.up();
      await btn(adminPage, '转交').click();
      await adminPage.locator('.ant-modal').waitFor();
      await adminPage.locator('.ant-modal .ant-select').click();
      await sleep(400);
      await shot(adminPage, `chat-admin-5-transfer`);
      await adminPage.locator('.ant-select-item-option', { hasText: agent2.name }).click();
      await adminPage.locator('.ant-modal-footer .ant-btn-primary').click();
      await adminPage.waitForSelector('.ant-modal', { state: 'hidden', timeout: 10000 });
      await sleep(1500);
      await page.waitForFunction((n) => (document.querySelector('.convo-status')?.textContent || '').includes(n), agent2.name, { timeout: 20000 });
      await bshot(page, tag, '13-transferred', first);
      const e = await agent2.call('POST', `/api/admin/v1/chat/sessions/${sid.id}/end`, undefined, true);
      if (e.status >= 300) throw new Error(`新接待人结束会话 ${e.status}`);
      // 演示坐席用完即下线：它在线时后面各轮的新会话会排队，留言模式就看不到了
      if (heart) { clearInterval(heart); heart = null; }
      await agent2.call('PUT', '/api/admin/v1/chat/presence', { status: 'OFFLINE' });
      ok(`${tag}: 转交给演示坐席，买家状态栏换了接待人`);
    });
  } else {
    await guard(`${tag}/end`, async () => {
      await btn(adminPage, '结束会话').click();
      await adminPage.locator('.ant-popconfirm .ant-btn-primary, .ant-popover .ant-btn-primary').click();
    });
  }
  await guard(`${tag}/closed`, async () => {
    await page.waitForFunction(() => /ended|已结束/i.test(document.querySelector('.convo-status')?.textContent || '') || /has ended|已结束/.test(document.body.innerText), null, { timeout: 20000 });
    await sleep(500);
    await bshot(page, tag, '14-closed', first);
    if (first) await shot(adminPage, `chat-admin-6-closed`);
  });
  // 买家：收起后再开 → 菜单 → 清除此设备上的对话
  await guard(`${tag}/clear`, async () => {
    await openPanel(page);
    await page.locator('.convo-minimize[aria-controls=convo-menu]').click();
    await bshot(page, tag, '15-menu', first);
    const item = page.locator('.convo-item').nth(1);
    await item.click();
    await sleep(300);
    await item.click();
    await page.waitForFunction(() => !document.querySelector('.convo-log .convo-text'), null, { timeout: 15000 }).catch(() => {});
    await sleep(800);
    await bshot(page, tag, '16-cleared', first);
    const cur = await page.evaluate(async () => (await fetch('/api/b2b/v1/chat/sessions/current')).status);
    if (cur !== 204) note(`${tag}/clear`, `清除后 current 应 204：${cur}`);
    else ok(`${tag}: 清除此设备上的对话 → current 204`);
  });
  // “转人工”：坐席在线时新会话的快捷问题旁有这个按钮（留言模式不显示）。点它 → 会话排队 → 买家自己结束对话
  await guard(`${tag}/handoff`, async () => {
    await page.reload();
    await page.waitForSelector('.convo-launcher, .mobile-product-bar .convo-entry', { state: 'attached', timeout: 20000 });
    await openPanel(page);
    const person = page.locator('.convo-chip:visible, .convo-person:visible').filter({ hasText: /转人工|Talk to a person/i });
    await person.first().waitFor({ timeout: 15000 });
    await person.first().click();
    await page.waitForFunction(() => /Waiting for our team|正在等待业务团队/.test(document.querySelector('.convo-status')?.textContent || ''), null, { timeout: 15000 });
    await sleep(800);
    const s = await newestSession(admin, page);
    state.sessions.push(s?.id);
    if (s?.status !== 'WAITING_HUMAN') note(`${tag}/handoff`, `点“转人工”后会话应排队：${s?.status}`);
    await bshot(page, tag, '17-handoff', first);
    await page.locator('.convo-minimize[aria-controls=convo-menu]').click();
    await page.locator('.convo-item').first().click(); // 结束对话
    await page.waitForFunction(() => /Conversation ended|对话已结束/.test(document.querySelector('.convo-status')?.textContent || ''), null, { timeout: 15000 });
    ok(`${tag}: 点“转人工” → 会话排队（${s?.status}）→ 买家结束对话`);
  });
  await ctx.close();
}

// ---------------------------------------------------------------- 步 4：AI 接待

// dev 的 claude-mock 在另一台机器上经 Tailscale 访问，偶发连接失败时这一轮 AI 转成留言：没回答就再发一次（最多 2 次，次数记入 state.aiRetries 写进报告）
async function askAi(page, text, state, k = null) {
  const n = k ?? await page.locator('.convo-msg.is-ai').count();
  for (let attempt = 0; attempt < 3; attempt++) {
    await say(page, text);
    const ok1 = await page.waitForFunction((c) => document.querySelectorAll('.convo-msg.is-ai').length > c, n, { timeout: attempt === 2 ? 45000 : 20000 }).then(() => true).catch(() => false);
    if (ok1) return attempt;
    state.aiRetries = (state.aiRetries || 0) + 1;
  }
  throw new Error('AI 三次都没有回答');
}

async function aiFlow(browser, admin, adminPage, lang, vp, first, state) {
  const tag = `ai-${lang}-${vp}`;
  const ip = nextIp();
  const ctx = await browser.newContext({ viewport: VIEWPORTS[vp], locale: lang === 'zh' ? 'zh-CN' : 'en-US', baseURL: SITE, ...BUYER_UA });
  // 经 Cloudflare（staging）时客户端不能带 CF-Connecting-IP（边缘拒绝，错误 1000），来源 IP 由边缘写入
  if (!STAGING) await ctx.route('**/api/b2b/v1/**', (route) => route.continue({ headers: { ...route.request().headers(), 'cf-connecting-ip': ip } }));
  const page = await ctx.newPage();
  watch(page, `buyer-${tag}`);
  failShot = page;
  const who = { company: `Walk AI ${RUN} ${lang}${vp}`, name: `Walk AI ${lang}${vp}`, email: `demo-b2b-${RUN}-ai${lang}${vp}@example.test` };
  const sid = {};
  await admin.call('PUT', '/api/admin/v1/chat/presence', { status: 'OFFLINE' });

  await guard(`${tag}/open`, async () => {
    await page.goto(P(lang, '/product-enamel-pin-set'));
    await page.waitForSelector('body.has-chat-launcher', { timeout: 20000 });
    state.ref = await page.evaluate(() => document.querySelector('.product-info [data-inquiry-add]')?.dataset.ref || 'VS-GC-101');
    await openPanel(page);
    await page.waitForFunction(() => /AI/.test(document.querySelector('.convo-status')?.textContent || ''), null, { timeout: 15000 }).catch(() => note(`${tag}/open`, '面板状态栏没有显示 AI 助手（无坐席且 chat.ai 开时应是 AI 接待）'));
    await sleep(400);
    await bshot(page, tag, '1-ai-open', first);
    ok(`${tag}: AI 接待的面板（状态栏：${(await page.locator('.convo-status').innerText()).trim()}）`);
  });
  const q1 = lang === 'zh' ? `${state.ref ?? 'VS-GC-101'} 可以印我们公司的 Logo 吗？${RUN}` : `Can you customize ${state.ref ?? 'VS-GC-101'} with our logo? ${RUN}`;
  await guard(`${tag}/answer`, async () => {
    await say(page, q1);
    // 正在输入：AI 回答前一两秒（安静期 + 模型）；mock 很快，抓不到就记下
    const typing = await page.locator('.convo-typing:visible').first().waitFor({ timeout: 5000 }).then(() => true).catch(() => false);
    if (typing) await bshot(page, tag, '2-typing', first); else note(`${tag}/typing`, '没有抓到“正在输入”（回答太快或 aiPending 没推到页面）');
    if (!(await page.locator('.convo-msg.is-ai').count())) {
      const got = await page.locator('.convo-msg.is-ai').first().waitFor({ timeout: 20000 }).then(() => true).catch(() => false);
      if (!got) { state.aiRetries = (state.aiRetries || 0) + 1; await askAi(page, q1, state, 0); }
    }
    await page.locator('.convo-refs a').first().waitFor({ timeout: 10000 }).catch(() => note(`${tag}/answer`, 'AI 回答里没有引用商品链接'));
    await sleep(500);
    const href = await page.locator('.convo-refs a').first().getAttribute('href').catch(() => null);
    if (href && !/product-/.test(href)) note(`${tag}/answer`, `引用链接不是商品页：${href}`);
    if (!(await page.locator('.convo-disclaimer:visible').count())) note(`${tag}/answer`, '看不到“AI 回答仅供参考”免责声明');
    await bshot(page, tag, '3-answer', first);
    const s0 = await newestSession(admin, page);
    sid.id = s0?.id; state.sessions.push(s0?.id);
    if (s0?.status !== 'AI_ACTIVE') note(`${tag}/answer`, `无坐席时应是 AI_ACTIVE：${s0?.status}`);
    ok(`${tag}: AI 回答（正在输入${typing ? '' : '没抓到'}、引用链接 ${href}、免责声明）`);
  });
  // AI 接待状态下的“留下联系方式”链接（eed7915）：点开卡片 → 暂不填写 → 先清除此设备上的对话（避免后面问价的会话被重发顶掉）
  await guard(`${tag}/leave`, async () => {
    const leave = page.locator('.convo-leave:visible');
    await leave.first().waitFor({ timeout: 15000 });
    await leave.first().click();
    await page.waitForSelector('.convo-card', { timeout: 10000 });
    await sleep(500);
    await bshot(page, tag, '4a-leave-contact', first);
    await page.locator('.convo-card-actions .text-button').click();
    await page.locator('.convo-minimize[aria-controls=convo-menu]').click();
    await page.locator('.convo-item').nth(1).click();
    await sleep(300);
    await page.locator('.convo-item').nth(1).click();
    await page.waitForFunction(() => !document.querySelector('.convo-log .convo-text'), null, { timeout: 15000 }).catch(() => {});
    await sleep(800);
    ok(`${tag}: AI 状态下点“留下联系方式”→ 联系卡打开；暂不填写，清除此设备上的对话`);
  });
  await guard(`${tag}/pricing`, async () => {
    const q2 = lang === 'zh' ? `${state.ref ?? 'VS-GC-101'} 价格多少？` : `What is the price of ${state.ref ?? 'VS-GC-101'}?`;
    await askAi(page, q2, state);
    await page.waitForSelector('.convo-card', { timeout: 15000 });
    await sleep(400);
    await bshot(page, tag, '4-pricing-card', first);
    await page.fill('.convo-card [name=company]', who.company);
    await page.fill('.convo-card [name=contact_name]', who.name);
    await page.fill('.convo-card [name=email]', who.email);
    await page.fill('.convo-card [name=target_market]', 'United States');
    await page.check('.convo-card [name=consent]');
    const resp = page.waitForResponse((r) => /\/chat\/sessions\/.+\/contact/.test(r.url()) && r.request().method() === 'POST', { timeout: 30000 });
    await page.locator('.convo-card [type=submit]').click();
    const r = await resp;
    if (r.status() !== 201) note(`${tag}/pricing`, `联系卡提交 ${r.status()}`);
    if (first) state.oppCompany = who.company;
    state.aiSessions = state.aiSessions || [];
    const sp = await newestSession(admin, page);
    sid.id = sp?.id; state.sessions.push(sp?.id);
    state.aiSessions.push({ tag, id: sid.id });
    ok(`${tag}: 问价 → AI 回答 + 联系卡 → 提交 ${r.status()}`);
  });
  // 转人工（没有坐席）：新会话里点“转人工”，AI 回应、仍是 AI 接待
  await guard(`${tag}/handoff`, async () => {
    await page.locator('.convo-minimize[aria-controls=convo-menu]').click();
    await page.locator('.convo-item').nth(1).click();
    await sleep(300);
    await page.locator('.convo-item').nth(1).click();
    await sleep(800);
    await page.reload();
    await page.waitForSelector('.convo-launcher, .mobile-product-bar .convo-entry', { state: 'attached', timeout: 20000 });
    await openPanel(page);
    const person = page.locator('.convo-chip:visible, .convo-person:visible').filter({ hasText: /转人工|Talk to a person/i });
    await person.first().waitFor({ timeout: 15000 });
    await person.first().click();
    // 没有坐席时“转人工”不排队也不一定有 AI 回答：看会话状态与面板上多出来的提示
    await sleep(3500);
    const s1 = await newestSession(admin, page);
    state.handoffNote = (await page.locator('.convo-log').innerText().catch(() => '')).split('\n').filter(Boolean).slice(-2).join(' | ');
    state.sessions.push(s1?.id);
    if (s1?.status !== 'AI_ACTIVE') note(`${tag}/handoff`, `没有坐席时转人工不该排队：${s1?.status}`);
    await bshot(page, tag, '5-handoff', first);
    ok(`${tag}: 没有坐席点“转人工”：会话仍是 ${s1?.status}；面板末尾：${state.handoffNote}`);
  });
  await ctx.close();
}

async function aiAdminPages(browser, admin, adminPage, state) {
  // 坐席台：第一个会话的总结（任务每 15 秒一轮）与默认译文视图
  await guard('admin/ai-summary', async () => {
    const id = state.aiSessions?.[0]?.id;
    if (!id) throw new Error('没有 AI 会话可看');
    await adminPage.goto(`/chat/desk?session=${id}`);
    let seen = false;
    for (let i = 0; i < 9 && !seen; i++) {
      await adminPage.waitForSelector('[role=log]', { timeout: 20000 });
      seen = (await adminPage.getByText(/AI 生成，以原文为准/).count()) > 0;
      if (!seen) { await sleep(15000); await adminPage.reload(); }
    }
    if (!seen) throw new Error('2 分钟内坐席台没有出现总结卡');
    await sleep(800);
    await shot(adminPage, 'ai-admin-1-summary');
    const seg = adminPage.locator('.ant-segmented-item', { hasText: '原文' }).first();
    if (await seg.count()) { await seg.click(); await sleep(500); await shot(adminPage, 'ai-admin-2-original'); }
    ok('坐席台：总结卡（AI 生成，以原文为准）与译文 / 原文视图');
  });
  await guard('admin/ai-opportunity', async () => {
    const items = (await admin.call('GET', `/api/admin/v1/b2b/opportunities?keyword=${encodeURIComponent(state.oppCompany || `Walk AI ${RUN}`)}`)).json?.items;
    const no = items?.[0]?.opportunityNo;
    if (!no) throw new Error('找不到联系卡建出的商机');
    await adminPage.goto(`/b2b/opportunities/${no}`);
    await adminPage.getByText(/AI 生成，以原文为准|聊天总结|总结/).first().waitFor({ timeout: 20000 });
    await adminPage.getByText(/总结/).first().scrollIntoViewIfNeeded().catch(() => {});
    await sleep(800);
    await shot(adminPage, 'ai-admin-3-opportunity-timeline');
    ok(`商机 ${no}：时间线里的聊天总结`);
  });
  await guard('admin/ai-reports', async () => {
    await adminPage.goto('/b2b/reports');
    await adminPage.waitForSelector('.ant-card, .ant-statistic', { timeout: 20000 });
    await sleep(1500);
    await shot(adminPage, 'ai-admin-4-reports');
    ok('后台 B2B 报表页');
  });
  await guard('admin/ai-kb', async () => {
    await adminPage.goto('/b2b/kb');
    await adminPage.waitForSelector('.ant-table, .ant-alert', { timeout: 20000 });
    await sleep(1500);
    await shot(adminPage, 'ai-admin-5-kb-watermark');
    ok('知识库页（水位提示）');
  });
  // 后台采购商页（1280 与 390）：列表、详情
  await guard('admin/companies', async () => {
    const q = encodeURIComponent(state.oppCompany || `Walk AI ${RUN}`);
    const items = (await admin.call('GET', `/api/admin/v1/b2b/companies?keyword=${q}`)).json?.items;
    const id = items?.[0]?.companyId;
    if (!id) throw new Error('采购商列表里找不到走查联系卡建出的公司');
    state.companyId = id;
    await adminPage.goto('/b2b/companies');
    await adminPage.waitForSelector('.ant-table', { timeout: 20000 });
    await sleep(1200);
    await shot(adminPage, 'ai-admin-8-companies');
    await adminPage.goto(`/b2b/companies/${id}`);
    await adminPage.waitForSelector('.ant-descriptions, .ant-card', { timeout: 20000 });
    await sleep(1500);
    await shot(adminPage, 'ai-admin-9-company-detail');
    ok(`采购商页：列表与详情（公司 ${id}）`);
  });
  await guard('admin/ai-mobile', async () => {
    const c = await browser.newContext({ viewport: VIEWPORTS.m, baseURL: ADMIN, locale: 'zh-CN', storageState: await admin.ctx.storageState() });
    const p = await c.newPage();
    watch(p, 'admin-ai-mobile');
    for (const [url, name] of [['/b2b/companies', 'ai-admin-10-companies-390'], [`/b2b/companies/${state.companyId ?? ''}`, 'ai-admin-11-company-detail-390'], ['/b2b/reports', 'ai-admin-6-reports-390'], [`/chat/desk?session=${state.aiSessions?.[0]?.id ?? ''}`, 'ai-admin-7-desk-390']]) {
      await p.goto(url);
      await sleep(2500);
      await shot(p, name);
    }
    await c.close();
  });
}

// ---------------------------------------------------------------- 主流程

const s = secrets();
const browser = await chromium.launch();
const state = { sessions: [], oppCompany: null };
let admin = null; let agent2 = null; let flagsRestore = {}; let heart = null;
try {
  admin = await apiLogin(browser, s.email, s.password, s.totp);
  // 开关：先记原值，结束恢复原值
  const flags = (await admin.call('GET', '/api/admin/v1/system/feature-flags')).json;
  const setFlag = async (k, enabled) => {
    const f = (await admin.call('GET', '/api/admin/v1/system/feature-flags')).json.find((x) => x.key === k);
    if (!f) throw new Error(`开关 ${k} 不存在`);
    if (!(k in flagsRestore)) flagsRestore[k] = !!f.enabled;
    if (!!f.enabled === enabled) return;
    const r = await admin.call('PUT', `/api/admin/v1/system/feature-flags/${k}`, { enabled, rules: f.rules, version: f.version, reason: `chat_walk ${RUN}` });
    if (r.status >= 300) throw new Error(`设置 ${k} 失败 ${r.status}`);
  };
  if (AI) {
    await setFlag('agent.suggest-only', false);
    for (const k of ['agent.ai', 'chat.enabled', 'chat.ai', 'chat.translate', 'b2b.inquiry', 'b2b.account']) await setFlag(k, true);
  } else {
    for (const k of ['chat.enabled', 'b2b.inquiry', 'b2b.account']) await setFlag(k, true);
    if (flags.find((x) => x.key === 'chat.ai')?.enabled) throw new Error('chat.ai 开着：步 3 走查只验人工');
  }
  if (AI) await sleep(30000); // 刚打开 chat.ai 时第一条消息偶尔被转成留言（步 4 走查第 1 轮 en-d 的现象），给开关生效留一点时间
  for (let i = 0; i < 20; i++) { const c = await (await fetch(`${SITE}/api/b2b/v1/config`)).json(); if (c.chatEnabled && c.inquiryEnabled && (!AI || c.aiEnabled)) break; await sleep(2000); }
  // 此刻不能有别人在线：留言模式要在“没有坐席”下才看得到（上一次走查的演示坐席心跳要最多 90 秒才过期）
  for (let i = 0; i < 40; i++) {
    const online = (await admin.call('GET', '/api/admin/v1/chat/agents')).json || [];
    if (!online.some((a) => a.name !== 'Administrator')) break;
    if (i === 39) throw new Error(`有别人在线：${online.map((a) => a.name).join(', ')}`);
    await sleep(5000);
  }
  // 演示坐席（转交目标）：临时账号，结束停用（AI 走查不需要）
  if (!AI) {
  const pwd = `Walk-${randomBytes(12).toString('base64url')}`;
  const email = `demo-b2b-walk-${RUN}@example.test`;
  const made = await admin.call('POST', '/api/admin/v1/system/accounts', { loginEmail: email, name: `Walk Agent ${RUN}`, roleIds: ['32'] }, true);
  if (made.status >= 300) throw new Error(`建演示坐席 ${made.status} ${made.json?.code}`);
  const acct = made.json.accountId;
  agent2 = await apiLogin(browser, email, made.json.initialPassword, null, { enroll: true });
  agent2.name = `Walk Agent ${RUN}`; agent2.id = acct;
  // 演示坐席只在转交那一步才上线（它在线时新会话会排队，留言模式就看不到了）
  agent2.up = async () => {
    const on = await agent2.call('PUT', '/api/admin/v1/chat/presence', { status: 'ONLINE' });
    if (on.status >= 300) throw new Error(`演示坐席上线 ${on.status}`);
    heart = setInterval(() => { agent2.call('POST', '/api/admin/v1/chat/presence/heartbeat').catch(() => {}); }, 30000);
  };
  }

  // 后台浏览器页面（主管理员，桌面 1280）
  const adminCtx = admin.ctx;
  const adminPage = await (async () => {
    const st = await adminCtx.storageState();
    const c = await browser.newContext({ viewport: { width: 1280, height: 900 }, baseURL: ADMIN, locale: 'zh-CN', storageState: st });
    const p = await c.newPage();
    watch(p, 'admin-desk');
    return p;
  })();
  const only = arg('only') ? arg('only').split(',') : ['en-d', 'zh-m', 'zh-d', 'en-m'];
  let first = true;
  for (const key of only) {
    const [lang, vp] = key.split('-');
    if (AI) await aiFlow(browser, admin, adminPage, lang, vp, first, state);
    else await chatFlow(browser, admin, adminPage, agent2, lang, vp, first, state);
    first = false;
  }
  if (AI) await aiAdminPages(browser, admin, adminPage, state);
  else {
  // 后台：历史、设置、商机详情里的原始对话
  await guard('admin/history', async () => {
    await admin.call('PUT', '/api/admin/v1/chat/presence', { status: 'OFFLINE' });
    await adminPage.goto('/chat/desk');
    await adminPage.getByText('历史会话').click();
    await adminPage.waitForSelector('[role=list]', { timeout: 15000 });
    await sleep(1000);
    await shot(adminPage, 'chat-admin-7-history');
  });
  await guard('admin/settings', async () => {
    await adminPage.goto('/chat/settings');
    await adminPage.waitForSelector('form', { timeout: 15000 });
    await sleep(800);
    await shot(adminPage, 'chat-admin-8-settings');
  });
  await guard('admin/opportunity-chat', async () => {
    const items = (await admin.call('GET', `/api/admin/v1/b2b/opportunities?keyword=${encodeURIComponent(state.oppCompany || `Walk Chat ${RUN}`)}`)).json?.items;
    const no = items?.[0]?.opportunityNo;
    if (!no) throw new Error('找不到联系卡建出的商机');
    await adminPage.goto(`/b2b/opportunities/${no}`);
    await adminPage.getByRole('button', { name: /查看原始对话/ }).click();
    await adminPage.waitForSelector('.ant-drawer-open', { timeout: 15000 });
    await sleep(1500);
    await shot(adminPage, 'chat-admin-9-opportunity-transcript');
    ok(`商机 ${no}：详情里“查看原始对话”抽屉`);
  });
  // 手机宽度的坐席台
  await guard('admin/mobile', async () => {
    const c = await browser.newContext({ viewport: VIEWPORTS.m, baseURL: ADMIN, locale: 'zh-CN', storageState: await adminCtx.storageState() });
    const p = await c.newPage();
    watch(p, 'admin-desk-mobile');
    await p.goto('/chat/desk');
    await p.waitForSelector('[aria-label="接待状态"], h4', { timeout: 20000 });
    await sleep(1200);
    await shot(p, 'chat-admin-10-desk-390');
    await c.close();
  });
  }
} catch (e) {
  note('walk', String(e.message || e).split('\n')[0]);
} finally {
  if (heart) clearInterval(heart);
  try {
    if (admin) {
      await admin.call('PUT', '/api/admin/v1/chat/presence', { status: 'OFFLINE' });
      if (agent2) await agent2.call('PUT', '/api/admin/v1/chat/presence', { status: 'OFFLINE' });
      // 走查建的会话：关闭会置“待跟进”，演示数据不留在真实待办里
      for (const id of state.sessions.filter(Boolean)) await admin.call('POST', `/api/admin/v1/chat/sessions/${id}/followup/clear`, undefined, true);
      if (agent2?.id) await admin.call('POST', `/api/admin/v1/system/accounts/${agent2.id}/disable`, undefined, true);
      const flags = (await admin.call('GET', '/api/admin/v1/system/feature-flags')).json || [];
      for (const [k, orig] of Object.entries(flagsRestore)) {
        const f = flags.find((x) => x.key === k);
        if (f && !!f.enabled !== orig) await admin.call('PUT', `/api/admin/v1/system/feature-flags/${k}`, { enabled: orig, rules: f.rules, version: f.version, reason: `chat_walk ${RUN} 恢复` });
      }
    }
  } catch (e) { note('cleanup', String(e.message || e)); }
  await browser.close();
}
fs.writeFileSync(REPORT, JSON.stringify({ run: RUN, aiRetries: state.aiRetries || 0, findings, issues, expectedDuringOffline: expected }, null, 2));
console.log(`\n问题 ${findings.length} 条；控制台 / 页面 / 请求问题 ${issues.length} 条；预期项（断网窗口内的、事件流被浏览器中止） ${expected.length} 条（${REPORT}）`);
for (const c of issues) console.log(`  ${c.label} ${c.kind} ${c.text}`);
process.exit(findings.length || issues.length ? 1 : 0);
