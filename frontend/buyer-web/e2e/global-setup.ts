import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname } from "node:path";
import { request } from "@playwright/test";
import { ADMIN_STATE, adminContext, BACKEND, call, totp } from "./support/admin";
import { clearPayRiskCounters } from "./support/channels";

/** 本地运行时保存绑定后的 TOTP 密钥（.e2e-auth 不入库），之后的运行用它登录；也可用 E2E_ADMIN_TOTP_SECRET 指定。 */
const TOTP_FILE = ".e2e-auth/admin-totp";

/** 有真实后端时：员工登录（首次绑定 TOTP）一次，保存会话供各 worker 复用。没有后端时什么都不做。 */
export default async function globalSetup() {
  if (!BACKEND) return;
  // 上一轮留下的付款风控计数（1 小时窗口）不带到这一轮（变更 iteration-5 #455）
  clearPayRiskCounters();
  const email = process.env.E2E_ADMIN_EMAIL ?? "admin@example.test";
  const password = process.env.E2E_ADMIN_PASSWORD;
  if (!password) throw new Error("E2E_BACKEND_URL is set but E2E_ADMIN_PASSWORD is missing");
  // 登录限频窗口 15 分钟：上一轮保存的会话仍有效就复用，反复跑 E2E 不消耗登录次数
  if (existsSync(ADMIN_STATE)) {
    const reuse = await request.newContext({ baseURL: BACKEND, storageState: ADMIN_STATE });
    const alive = (await reuse.get("/api/admin/v1/session")).ok();
    await reuse.dispose();
    if (alive) return ensureStorefrontCategory();
  }
  const api = await request.newContext({ baseURL: BACKEND });
  // 先取 XSRF Cookie（非 GET 请求要求双提交）
  await api.get("/api/admin/v1/session");
  const xsrf = async () => (await api.storageState()).cookies.find((c) => c.name === "XSRF-TOKEN")?.value ?? "";
  const secret = process.env.E2E_ADMIN_TOTP_SECRET ?? (existsSync(TOTP_FILE) ? readFileSync(TOTP_FILE, "utf8").trim() : "");
  mkdirSync(dirname(ADMIN_STATE), { recursive: true });
  const login = await api.post("/api/admin/v1/auth/login", {
    data: { email, password, totp: secret ? totp(secret) : undefined },
    headers: { "X-XSRF-TOKEN": await xsrf() },
  });
  if (!login.ok()) throw new Error(`admin login failed: ${login.status()} ${await login.text()}`);
  const body = await login.json();
  if (body.status === "MFA_ENROLL_REQUIRED") {
    const enroll = await api.post("/api/admin/v1/auth/mfa/enroll", {
      data: { enrollToken: body.enrollToken, totp: totp(body.totpSecret) },
      headers: { "X-XSRF-TOKEN": await xsrf() },
    });
    if (!enroll.ok()) throw new Error(`TOTP enroll failed: ${enroll.status()} ${await enroll.text()}`);
    writeFileSync(TOTP_FILE, body.totpSecret, { mode: 0o600 });
  }
  await api.storageState({ path: ADMIN_STATE });
  await api.dispose();
  await ensureStorefrontCategory();
}

/** 全新环境（e2e-nightly）没有前台类目，买家站的类目页是空的：没有时建一个；已有数据的环境不动。 */
async function ensureStorefrontCategory() {
  const api = await adminContext();
  try {
    const path = "/api/admin/v1/catalog/frontend-categories";
    const tree = (await call(api, "GET", path)) as unknown[];
    if (tree.length === 0) await call(api, "POST", path, { parentId: "0", name: "E2E Home", sort: 1, enabled: true });
  } finally {
    await api.dispose();
  }
}
