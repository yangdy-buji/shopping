// PayPal 沙箱买家批准（只用于 www.sandbox.paypal.com）。浏览器资料在 ~/.cache/shop-baseline/paypal-profile，但沙箱结账登录关闭即失效，通常每轮都要登录；
// 未登录时用环境变量 PAYPAL_SANDBOX_BUYER_EMAIL / PAYPAL_SANDBOX_BUYER_PASSWORD 登录（只经环境变量，不落文件、不打印）；
// 需要验证码时等文件 ~/.cache/shop-baseline/paypal-otp（协调人写入，读后删除）。都没有时 BL_HEADED=1 打开有界面的浏览器等人工登录（15 分钟），登录后自动点 Pay；每轮截图存 ~/.cache/shop-baseline/paypal-last.png。
import fs from 'node:fs';
import path from 'node:path';
import { chromium } from './pw.mjs';
const url = process.argv[2];
if (!/^https:\/\/www\.sandbox\.paypal\.com\//.test(url || '')) { console.error('只接受 sandbox 批准链接'); process.exit(2); }
const home = process.env.HOME;
const profile = path.join(home, '.cache/shop-baseline/paypal-profile');
const otpFile = path.join(home, '.cache/shop-baseline/paypal-otp');
fs.mkdirSync(profile, { recursive: true });
const email = process.env.PAYPAL_SANDBOX_BUYER_EMAIL || 'buyer@vsmall.cc';
const password = process.env.PAYPAL_SANDBOX_BUYER_PASSWORD || '';
const headed = process.env.BL_HEADED === '1';
const ctx = await chromium.launchPersistentContext(profile, { headless: !headed, viewport: { width: 1200, height: 900 } });
const page = ctx.pages()[0] || await ctx.newPage();
const deadline = Date.now() + (headed ? 15 : 8) * 60 * 1000;
const shot = path.join(home, '.cache/shop-baseline/paypal-last.png');
const click = async (sel) => { const l = page.locator(sel).first(); if (await l.isVisible().catch(() => false)) { await l.click(); return true; } return false; };
await page.goto(url, { waitUntil: 'domcontentloaded', timeout: 60000 });
let state = 'start';
while (Date.now() < deadline) {
  await page.waitForTimeout(2500);
  if (headed) await page.screenshot({ path: shot }).catch(() => {});
  if (headed) {  // 诊断：可见按钮名写入 paypal-debug.log（不含输入框内容）
    const names = await page.getByRole('button').filter({ visible: true }).allInnerTexts().catch(() => []);
    fs.appendFileSync(path.join(home, '.cache/shop-baseline/paypal-debug.log'), `${new Date().toISOString()} ${page.url().split('?')[0]} [${names.map(x => x.trim()).join(' | ')}]\n`);
  }
  if (await page.locator('#email').isVisible().catch(() => false)) {
    if (state !== 'email') { await page.fill('#email', email); await click('#btnNext'); state = 'email'; continue; }
  }
  if (await page.locator('#password').isVisible().catch(() => false)) {
    if (!password) { console.log('NEED_LOGIN：登录态失效，需要 PAYPAL_SANDBOX_BUYER_PASSWORD 或 BL_HEADED=1 人工登录'); if (!headed) break; continue; }
    if (state !== 'password') { await page.fill('#password', password); await click('#btnLogin'); state = 'password'; continue; }
  }
  const otpInput = page.locator('input[name="otpCode"], input[autocomplete="one-time-code"], #otpCode, input[id^="ci-otpCode"]').first();
  if (await otpInput.isVisible().catch(() => false)) {
    if (await click('button:has-text("Send"), button:has-text("Next"):visible')) { console.log('OTP_SENT'); }
    if (fs.existsSync(otpFile)) {
      const code = fs.readFileSync(otpFile, 'utf8').trim(); fs.unlinkSync(otpFile);
      const boxes = page.locator('input[id^="ci-otpCode"]');
      if (await boxes.count() > 1) { for (let i = 0; i < code.length; i++) await boxes.nth(i).fill(code[i]); } else { await otpInput.fill(code); }
      await click('button[type="submit"], button:has-text("Submit"), button:has-text("Continue")');
      state = 'otp';
    } else { console.log('NEED_OTP：等待验证码文件'); }
    continue;
  }
  // 只点可见的付款按钮（新版结账页按钮名就是 “Pay”，旧版为 Pay Now / Complete Purchase 等）；页面上可能有同名的隐藏按钮
  const payBtn = page.locator('#payment-submit-btn, button[data-id="payment-submit-btn"]')
    .or(page.getByRole('button', { name: /^(Pay|Pay Now|Complete Purchase|Continue to Review|Agree & Pay)$/ }))
    .filter({ visible: true }).first();
  if (await payBtn.count() && await payBtn.isEnabled().catch(() => false) && await payBtn.click().then(() => true, () => false)) {
    console.log('CLICKED_PAY'); state = 'paid';
    await page.waitForTimeout(6000);
    break;
  }
  if (state === 'paid') break;
}
await ctx.close();
console.log(`END state=${state}`);
process.exit(state === 'paid' ? 0 : 1);
