import { randomBytes, randomUUID } from "node:crypto";
import { mkdirSync } from "node:fs";
import { dirname } from "node:path";
import { request, type APIRequestContext } from "@playwright/test";
import { BACKEND, call, totp } from "./admin";

export interface Staff {
  accountId: string;
  /** Playwright 会话文件（.e2e-auth 不入库）；账号密码只在本函数内用过一次，不落盘、不打印。 */
  state: string;
  api: APIRequestContext;
}

/**
 * 第二名员工（双人复核要两个人）：后台建号 → 接口登录绑定 TOTP → 改初始密码 → 保存会话。全程走接口，不在页面输入密码，
 * 失败产物里不会有密码（同 scripts/demo/iteration-6/tags-rules-sla.py）。用完由 disableStaff 停用。
 */
export async function createStaff(admin: APIRequestContext, roleId = "1"): Promise<Staff> {
  const tag = randomUUID().slice(0, 8);
  const created = await call(admin, "POST", "/api/admin/v1/system/accounts", {
    loginEmail: `e2e.reviewer.${tag}@example.test`,
    name: `E2E reviewer ${tag}`,
    roleIds: [roleId],
  });
  // 显式清空：request.newContext 会继承 test.use 的 storageState，带上管理员 Cookie 登录会把管理员的会话 id 轮换掉
  const api = await request.newContext({ baseURL: BACKEND, storageState: { cookies: [], origins: [] } });
  await api.get("/api/admin/v1/session");
  const first = await call(api, "POST", "/api/admin/v1/auth/login", {
    email: `e2e.reviewer.${tag}@example.test`,
    password: created.initialPassword,
  });
  await call(api, "POST", "/api/admin/v1/auth/mfa/enroll", { enrollToken: first.enrollToken, totp: totp(first.totpSecret) });
  if ((await call(api, "GET", "/api/admin/v1/session")).mustChangePassword) {
    await call(api, "POST", "/api/admin/v1/auth/password", {
      currentPassword: created.initialPassword,
      newPassword: `E2e-${randomBytes(18).toString("base64url")}`,
    });
  }
  const state = `.e2e-auth/staff-${tag}.json`;
  mkdirSync(dirname(state), { recursive: true });
  await api.storageState({ path: state });
  return { accountId: created.accountId, state, api };
}

export async function disableStaff(admin: APIRequestContext, staff: Staff) {
  await call(admin, "POST", `/api/admin/v1/system/accounts/${staff.accountId}/disable`);
  await staff.api.dispose();
}
