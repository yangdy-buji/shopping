import { expect, type Page } from "@playwright/test";

/** 买家站（经网关，页面与 /api/buyer 同域）的接口调用与 OTP 登录；会话 Cookie 落在页面的浏览器上下文里。 */
export const MAILPIT = process.env.E2E_MAILPIT_URL;

async function xsrf(page: Page): Promise<string> {
  let token = (await page.context().cookies()).find((c) => c.name === "XSRF-TOKEN")?.value;
  if (!token) {
    await page.request.get("/api/buyer/v1/auth/providers");
    token = (await page.context().cookies()).find((c) => c.name === "XSRF-TOKEN")?.value;
  }
  return token ?? "";
}

export async function buyerGet(page: Page, path: string) {
  const res = await page.request.get(path);
  expect(res.ok(), `GET ${path} → ${res.status()} ${await res.text()}`).toBeTruthy();
  return res.json();
}

export async function buyerPost(page: Page, path: string, data: unknown) {
  const res = await page.request.post(path, { data, headers: { "X-XSRF-TOKEN": await xsrf(page) } });
  expect(res.ok(), `POST ${path} → ${res.status()} ${await res.text()}`).toBeTruthy();
  const text = await res.text();
  return text ? JSON.parse(text) : null;
}

/** OTP 登录：验证码从该环境的 Mailpit 读取（邮件主题含 6 位码）。 */
export async function buyerLogin(page: Page, email: string) {
  const sent = await buyerPost(page, "/api/buyer/v1/auth/otp/send", { email });
  let code: string | undefined;
  await expect
    .poll(
      async () => {
        const res = await fetch(`${MAILPIT}/api/v1/search?query=${encodeURIComponent(`to:"${email}"`)}`);
        const body = (await res.json()) as { messages?: Array<{ Subject: string }> };
        code = body.messages?.map((m) => /(\d{6})/.exec(m.Subject)?.[1]).find(Boolean);
        return code;
      },
      { timeout: 20_000 },
    )
    .toBeTruthy();
  await buyerPost(page, "/api/buyer/v1/auth/otp/verify", { challengeId: sent.challengeId, email, code });
}

/** 科罗拉多收货地址；门牌号随机（待付款配额按标准化地址计数，重复运行不互相占用）。 */
export async function addAddress(page: Page) {
  await buyerPost(page, "/api/buyer/v1/addresses", {
    address: {
      receiverName: "E2E Buyer",
      phone: "+13035550100",
      country: "US",
      region: "CO",
      city: "Denver",
      line1: `${1000 + Math.floor(Math.random() * 8000)} Glenarm Pl`,
      postalCode: "80202",
    },
    verified: false,
    isDefault: true,
  });
}
