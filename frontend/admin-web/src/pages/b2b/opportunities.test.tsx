import { act, cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, pick, renderPage } from "../../test-utils";
import { AssignRulesPage } from "./AssignRulesPage";
import { OpportunitiesPage } from "./OpportunitiesPage";
import { OpportunityDetail } from "./OpportunityDetail";
import { fingerprint } from "./b2bApi";
import { fileNameOf } from "./download";
import { filterOf, oppApi, urlParams } from "./opportunityApi";
import { lineCents, totalCents, formatCents } from "./quoteMath";

const B = "/api/admin/v1/b2b";
const NO = "OP-8K2F0001";
const SALES = ["b2b:listing", "b2b:opportunity", "b2b:contact"];
const LEAD = ["b2b:listing", "b2b:opportunity", "b2b:opportunity-lead", "b2b:contact"];
const ALL_ACTIONS = ["ADVANCE", "LOSE", "INVALIDATE", "NOTE", "SCHEDULE_FOLLOW_UP", "TRANSFER", "QUOTE"];
const TARGETS = ["QUOTED", "SAMPLING", "NEGOTIATING", "WON", "LOST", "INVALID"];

const contact = (over: Record<string, unknown> = {}) => ({
  contactId: "61",
  primary: true,
  verified: false,
  anonymized: false,
  name: "J***",
  email: "j***@acme.test",
  phone: "***1234",
  company: "Acme Gifts",
  market: "US",
  language: "en",
  ...over,
});
const inquiry = (over: Record<string, unknown> = {}) => ({
  inquiryNo: "IQ-0001",
  contactId: "61",
  source: "FORM",
  type: "WHOLESALE",
  signedIn: false,
  market: "US",
  quantityNote: "5000 pcs",
  message: "<b>Need badges</b>",
  language: "en",
  diffFields: ["company"],
  items: [{ slug: "badge", refNo: "VS-GC-101", title: { en: "Badge", zh: "徽章" } }],
  attachments: [{ attachmentId: "77", fileName: "logo.pdf", size: 2048 }],
  createdAt: "2026-11-24T10:05:00Z",
  ...over,
});
const detail = (over: Record<string, unknown> = {}) => ({
  opportunityNo: NO,
  version: 4,
  status: "FOLLOWING",
  queue: "SALES",
  type: "WHOLESALE",
  source: "FORM",
  company: "Acme Gifts",
  market: "US",
  owner: { id: "2", name: "Stella" },
  nextFollowAt: null,
  followDue: false,
  mergedFrom: [],
  createdAt: "2026-11-24T10:05:00Z",
  lastActivityAt: "2026-11-24T10:05:00Z",
  actions: ALL_ACTIONS,
  targets: TARGETS,
  contacts: [contact()],
  inquiries: [inquiry()],
  timeline: [
    { id: "9", type: "WEIRD_NEW_TYPE", actorType: "SYSTEM", createdAt: "2026-11-24T12:00:00Z" },
    { id: "11", type: "QUEUE", actorType: "STAFF", meta: { from: "OTHER", to: "SALES", by: "MERGE" }, createdAt: "2026-11-24T12:20:00Z" },
    { id: "10", type: "QUOTE", actorType: "STAFF", meta: { quoteNo: "QT-0003", version: "3", action: "DELETED" }, createdAt: "2026-11-24T12:10:00Z" },
    { id: "8", type: "STATUS", actorType: "SYSTEM", fromStatus: "FOLLOWING", toStatus: "QUOTED", meta: { by: "QUOTE" }, createdAt: "2026-11-24T11:30:00Z" },
    { id: "7", type: "NOTE", actorType: "STAFF", actor: { id: "2", name: "Stella" }, note: "已发邮件问图稿", originOpportunityNo: "OP-OLD00001", createdAt: "2026-11-24T11:20:00Z" },
    { id: "6", type: "INQUIRY", actorType: "BUYER", meta: { inquiryNo: "IQ-0001", source: "FORM" }, createdAt: "2026-11-24T10:05:00Z" },
  ],
  quotes: [],
  duplicates: [],
  ...over,
});
const row = (over: Record<string, unknown> = {}) => ({
  opportunityNo: NO,
  company: "Acme Gifts",
  contactName: "J***",
  market: "US",
  status: "NEW",
  queue: "SALES",
  type: "WHOLESALE",
  source: "FORM",
  owner: null,
  itemTitles: [{ en: "Badge", zh: "徽章" }],
  followDue: false,
  firstFollowOverdue: true,
  createdAt: "2026-11-24T10:05:00Z",
  lastActivityAt: "2026-11-24T10:05:00Z",
  version: 1,
  ...over,
});

type Hit = { status?: number; body?: unknown; raw?: string; headers?: Record<string, string> } | undefined;
let handler: (method: string, path: string, body: unknown, headers: Headers) => Hit;
function stub(permissions: string[], h: typeof handler) {
  handler = h;
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      const body = init?.body ? JSON.parse(String(init.body)) : undefined;
      calls.push({ method, path, body });
      const hit: Hit = path === "/api/admin/v1/session" ? { body: { staffId: "2", displayName: "Stella", permissions } } : handler(method, path, body, new Headers(init?.headers));
      if (hit?.raw !== undefined) return new Response(hit.raw, { status: 200, headers: hit.headers });
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status: hit?.status ?? (hit ? 200 : 404),
        headers: { "content-type": "application/json" },
      });
    }),
  );
}
const err = (status: number, code: string, message = code, details?: unknown): Hit => ({ status, body: { code, message, details } });
const GONE = err(404, "B2B_NOT_FOUND", "未找到该项内容。");
const CONFLICT = err(409, "B2B_CONFLICT");
const page = (items: unknown[]): Hit => ({ body: { items, total: items.length, page: 1, size: 20 } });
const isList = (m: string, p: string) => m === "GET" && p.startsWith(`${B}/opportunities?`);
const isDetail = (m: string, p: string) => m === "GET" && p === `${B}/opportunities/${NO}`;
const posts = (suffix: string) => calls.filter((c) => c.method === "POST" && c.path.endsWith(suffix));
/** 等权限载入（载入前按钮置灰）再点。 */
async function clickReady(name: RegExp) {
  await waitFor(() => expect((screen.getByRole("button", { name }) as HTMLButtonElement).disabled).toBe(false));
  fireEvent.click(screen.getByRole("button", { name }));
}
const LIST_ROUTE = { "/b2b/opportunities": "列表页" };
const openDetail = () => renderPage(<OpportunityDetail no={NO} />, `/b2b/opportunities/${NO}`, LIST_ROUTE);
/** 只给详情与自定义写接口的桩。 */
const withDetail = (permissions: string[], over: Record<string, unknown> = {}, h?: typeof handler) =>
  stub(permissions, (m, p, b, hd) => h?.(m, p, b, hd) ?? (isDetail(m, p) ? { body: detail(over) } : p === `${B}/assignable-staff` ? { body: [{ id: "2", name: "Stella" }, { id: "3", name: "Tom" }, { id: "4", name: "Lee", lead: true }] } : undefined));

beforeEach(() => {
  calls.length = 0;
  Object.assign(URL, { createObjectURL: vi.fn(() => "blob:x"), revokeObjectURL: vi.fn() });
});
afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe("商机列表", () => {
  it("待办卡片的链接带入筛选：statuses=NEW&queue=SALES、followDue=1（发给接口为 true）", async () => {
    stub(SALES, (m, p) => (isList(m, p) ? page([row()]) : p === `${B}/categories` ? { body: [] } : undefined));
    renderPage(<OpportunitiesPage />, "/b2b/opportunities?statuses=NEW&queue=SALES");
    expect(await screen.findByText(NO)).toBeTruthy();
    expect(calls.find((c) => isList("GET", c.path))!.path).toBe(`${B}/opportunities?statuses=NEW&queue=SALES&page=1&size=20`);
    cleanup();
    calls.length = 0;
    renderPage(<OpportunitiesPage />, "/b2b/opportunities?followDue=1");
    await screen.findByText(NO);
    expect(calls.find((c) => isList("GET", c.path))!.path).toBe(`${B}/opportunities?followDue=true&page=1&size=20`);
    expect((screen.getByLabelText("只看跟进到期") as HTMLInputElement).checked).toBe(true);
  });

  it("地址参数：多值、逗号、未知值与布尔；往返一致", () => {
    const f = filterOf(new URLSearchParams("statuses=NEW,WON&statuses=BOGUS&queue=X&mine=1&ownerId=9&page=-2&source=CHAT"));
    expect(f).toMatchObject({ statuses: ["NEW", "WON"], queue: undefined, owner: "mine", page: 1, source: "CHAT" });
    expect(filterOf(urlParams(f))).toEqual(f);
    expect(filterOf(new URLSearchParams("ownerId=abc")).owner).toBeUndefined();
    expect(oppApi.exportBody({ ...f, owner: "9" }, "r")).toMatchObject({ ownerId: "9", mine: false, unassigned: false, reason: "r" });
  });

  it("改筛选回到第 1 页并带上参数", async () => {
    stub(LEAD, (m, p) => (isList(m, p) ? page([row()]) : p === `${B}/categories` ? { body: [] } : p === `${B}/assignable-staff` ? { body: [{ id: "3", name: "Tom" }] } : undefined));
    renderPage(<OpportunitiesPage />, "/b2b/opportunities?page=3&queue=SALES");
    await screen.findByText(NO);
    await waitFor(() => expect(calls.some((c) => c.path === `${B}/assignable-staff`)).toBe(true));
    await pick("负责人", "Tom");
    await waitFor(() => expect(calls.at(-1)!.path).toBe(`${B}/opportunities?queue=SALES&ownerId=3&page=1&size=20`));
  });

  it("四态：加载中、没有数据、加载失败可重试、有数据（超时未跟进、未分派、掩码联系人）", async () => {
    let mode: "pending" | "empty" | "error" | "data" = "error";
    stub(["b2b:opportunity"], (m, p) => (isList(m, p) ? (mode === "error" ? err(500, "COMMON_INTERNAL", "boom") : mode === "empty" ? page([]) : page([row()])) : undefined));
    renderPage(<OpportunitiesPage />, "/b2b/opportunities");
    expect(document.querySelector(".ant-spin")).toBeTruthy();
    expect(await screen.findByText("加载失败")).toBeTruthy();
    expect(screen.queryByText("没有符合条件的商机")).toBeNull();
    mode = "empty";
    fireEvent.click(screen.getByRole("button", { name: /重\s*试/ }));
    expect(await screen.findByText("没有符合条件的商机")).toBeTruthy();
    cleanup();
    mode = "data";
    renderPage(<OpportunitiesPage />, "/b2b/opportunities");
    expect(await screen.findByText("超时未跟进")).toBeTruthy();
    expect(screen.getByText("J***")).toBeTruthy();
    // 没有 b2b:listing：不请求类目，也不给类目筛选
    expect(calls.some((c) => c.path.startsWith(`${B}/categories`))).toBe(false);
    expect(screen.queryByLabelText("展示类目")).toBeNull();
  });

  it("领取：带版本号；被别人领走（404）提示并刷新列表", async () => {
    let hit: Hit = { body: { opportunityNo: NO } };
    stub(SALES, (m, p) => (isList(m, p) ? page([row()]) : p === `${B}/categories` ? { body: [] } : m === "POST" && p.endsWith("/claim") ? hit : undefined));
    renderPage(<OpportunitiesPage />, "/b2b/opportunities");
    fireEvent.click(await screen.findByRole("button", { name: `领取 ${NO}` }));
    await waitFor(() => expect(posts("/claim")[0]?.body).toEqual({ version: 1 }));
    expect(await screen.findByText(`已领取 ${NO}，负责人是你`)).toBeTruthy();
    hit = GONE;
    const before = calls.filter((c) => isList(c.method, c.path)).length;
    fireEvent.click(await screen.findByRole("button", { name: `领取 ${NO}` }));
    expect(await screen.findByText("已被其他人领取")).toBeTruthy();
    await waitFor(() => expect(calls.filter((c) => isList(c.method, c.path)).length).toBeGreaterThan(before));
  });

  it("只有页码时不显示“清空筛选”；清空后去掉全部参数", async () => {
    stub(["b2b:opportunity"], (m, p) => (isList(m, p) ? page([row()]) : undefined));
    renderPage(<OpportunitiesPage />, "/b2b/opportunities?page=2");
    await screen.findByText(NO);
    expect(screen.queryByRole("button", { name: "清空筛选" })).toBeNull();
    cleanup();
    renderPage(<OpportunitiesPage />, "/b2b/opportunities?queue=SALES");
    fireEvent.click(await screen.findByRole("button", { name: "清空筛选" }));
    await waitFor(() => expect(calls.at(-1)!.path).toBe(`${B}/opportunities?page=1&size=20`));
  });

  it("已分派、已关闭、已合并的不给领取", async () => {
    stub(SALES, (m, p) => (isList(m, p) ? page([row({ opportunityNo: "A", owner: { id: "2", name: "Stella" } }), row({ opportunityNo: "B", status: "LOST" }), row({ opportunityNo: "C", mergedInto: NO })]) : p === `${B}/categories` ? { body: [] } : undefined));
    renderPage(<OpportunitiesPage />, "/b2b/opportunities");
    expect(await screen.findByText("A")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /^领取/ })).toBeNull();
  });

  it("导出：没有 b2b:contact 直接导出掩码，不出现明文选项", async () => {
    const click = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});
    stub(["b2b:opportunity"], (m, p) => (p.startsWith(`${B}/opportunities.csv`) ? { raw: "a,b", headers: { "content-disposition": 'attachment; filename="x.csv"' } } : isList(m, p) ? page([]) : undefined));
    renderPage(<OpportunitiesPage />, "/b2b/opportunities?statuses=NEW");
    await clickReady(/导出 CSV/);
    await waitFor(() => expect(click).toHaveBeenCalled());
    expect(calls.find((c) => c.path.includes(".csv"))!.path).toBe(`${B}/opportunities.csv?statuses=NEW`);
    expect(screen.queryByText("包含联系方式明文")).toBeNull();
  });

  it("导出明文：理由必填，走 POST（理由不进地址）；失败显示后端文案", async () => {
    vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});
    let hit: Hit = err(403, "COMMON_FORBIDDEN", "没有权限");
    stub(SALES, (m, p) => (m === "POST" && p === `${B}/opportunities/export` ? hit : isList(m, p) ? page([]) : p === `${B}/categories` ? { body: [] } : undefined));
    renderPage(<OpportunitiesPage />, "/b2b/opportunities?statuses=NEW&mine=1");
    await screen.findByText("没有符合条件的商机");
    await clickReady(/导出 CSV/);
    const dialog = await lastDialog();
    fireEvent.click(within(dialog).getByLabelText("包含联系方式明文"));
    const ok = within(dialog).getByRole("button", { name: /^导\s*出$/ }) as HTMLButtonElement;
    expect(ok.disabled).toBe(true);
    fireEvent.change(within(dialog).getByLabelText("导出理由"), { target: { value: " 客户回访 " } });
    expect(ok.disabled).toBe(false);
    fireEvent.click(ok);
    expect(await screen.findByText("没有权限")).toBeTruthy();
    hit = { raw: "a,b" };
    fireEvent.click(ok);
    await waitFor(() => expect(URL.createObjectURL).toHaveBeenCalled());
    const sent = posts("/export").at(-1)!;
    expect(sent.path).not.toContain("?");
    expect(sent.body).toMatchObject({ statuses: ["NEW"], mine: true, unassigned: false, reason: "客户回访" });
  });

  it("手工建：http 域名（没有 crypto.randomUUID）也能用，重试沿用 requestId，成功跳详情", async () => {
    const real = globalThis.crypto;
    vi.stubGlobal("crypto", { getRandomValues: (a: Uint8Array) => real.getRandomValues(a) });
    const seq: Hit[] = [err(500, "COMMON_INTERNAL", "boom"), { body: { opportunityNo: NO, inquiryNo: "IQ-1" } }];
    let n = 0;
    stub(["b2b:opportunity"], (m, p) => (m === "POST" && p === `${B}/opportunities` ? seq[n++] : isList(m, p) ? page([]) : undefined));
    renderPage(<OpportunitiesPage />, "/b2b/opportunities", { [`/b2b/opportunities/${NO}`]: "详情页" });
    await clickReady(/手工建商机/);
    const fill = async (name: string, value: string) => fireEvent.change(await screen.findByLabelText(name, { selector: "input" }), { target: { value } });
    await fill("公司", "Acme");
    await fill("联系人姓名", "Jane");
    await fill("邮箱", "not-an-email");
    await fill("目标市场", "US");
    // 业务员不能指定负责人（后端归自己）
    expect(within(await lastDialog()).queryByLabelText("负责人")).toBeNull();
    const submit = screen.getByRole("button", { name: /^建商机$/ });
    fireEvent.click(submit);
    expect(await screen.findByText("请填写正确的邮箱")).toBeTruthy();
    expect(posts("/opportunities")).toHaveLength(0);
    await fill("邮箱", "jane@acme.test");
    fireEvent.click(submit);
    expect(await screen.findByText("boom")).toBeTruthy();
    await waitFor(() => expect((screen.getByLabelText("公司") as HTMLInputElement).disabled).toBe(false));
    fireEvent.click(submit);
    expect(await screen.findByText("详情页")).toBeTruthy();
    const bodies = posts("/opportunities").map((c) => c.body as { requestId: string; language: string });
    expect(bodies[0]!.requestId).toMatch(/^[0-9a-f-]{36}$/);
    expect(bodies[1]!.requestId).toBe(bodies[0]!.requestId);
    expect(bodies[0]).toMatchObject({ company: "Acme", email: "jane@acme.test", type: "WHOLESALE", language: "en", listingSlugs: [] });
  });

  it("手工建：同一 requestId 换了内容被拒时，提示之前已提交成功", async () => {
    stub(["b2b:opportunity"], (m, p) => (m === "POST" ? err(422, "COMMON_IDEMPOTENCY_KEY_REUSED") : isList(m, p) ? page([]) : undefined));
    renderPage(<OpportunitiesPage />, "/b2b/opportunities");
    await clickReady(/手工建商机/);
    for (const [k, v] of [["公司", "A"], ["联系人姓名", "B"], ["邮箱", "c@d.test"], ["目标市场", "US"]] as const) fireEvent.change(await screen.findByLabelText(k, { selector: "input" }), { target: { value: v } });
    fireEvent.click(screen.getByRole("button", { name: /^建商机$/ }));
    expect(await screen.findByText(/之前已提交成功/)).toBeTruthy();
    // 有输入，关闭要确认
    fireEvent.click(document.querySelector(".ant-drawer-close")!);
    expect((await screen.findAllByText("有未保存的修改，确定放弃？")).length).toBeGreaterThan(0);
  });
});

describe("商机详情", () => {
  it("左需求右时间线：未验证标记、附件警示、留言按纯文本、未知时间线类型原样显示", async () => {
    withDetail(SALES);
    openDetail();
    expect(await screen.findByText("提交时未登录")).toBeTruthy();
    expect(screen.getByText("邮箱未验证")).toBeTruthy();
    expect(screen.getByText("<b>Need badges</b>")).toBeTruthy();
    expect(screen.getByText(/附件未做病毒扫描/)).toBeTruthy();
    expect(screen.getByText(/VS-GC-101/)).toBeTruthy();
    expect(screen.getByText("WEIRD_NEW_TYPE")).toBeTruthy();
    expect(screen.getByText("供应商与其他 → 销售（合并时更新）")).toBeTruthy();
    expect(screen.getByText("QT-0003 第 3 版：删除草稿")).toBeTruthy();
    expect(screen.getByText("已发邮件问图稿")).toBeTruthy();
    expect(screen.getByText("来自 OP-OLD00001")).toBeTruthy();
    expect(screen.getByText(/跟进中 → 已报价（发送报价后自动更新）/)).toBeTruthy();
    expect(screen.getByText("IQ-0001（来自询盘表单）")).toBeTruthy();
    // 业务员没有可疑重复、合并、匿名化
    expect(screen.queryByText("可疑重复")).toBeNull();
    expect(screen.queryByRole("button", { name: /匿名化/ })).toBeNull();
  });

  it("signedIn 为 null 不标“提交时未登录”；邮箱已验证不标", async () => {
    withDetail(SALES, { inquiries: [inquiry({ signedIn: null })], contacts: [contact({ verified: true })] });
    openDetail();
    await screen.findByText("IQ-0001（来自询盘表单）");
    expect(screen.queryByText("提交时未登录")).toBeNull();
    expect(screen.queryByText("邮箱未验证")).toBeNull();
    expect(screen.getByText("邮箱已验证")).toBeTruthy();
  });

  it("按 actions 显示动作：未分派的业务员只有领取", async () => {
    withDetail(SALES, { owner: null, actions: ["CLAIM"], targets: [] });
    openDetail();
    expect(await screen.findByRole("button", { name: /领\s*取/ })).toBeTruthy();
    for (const name of [/转\s*交/, /记备注/, /写报价/, /定跟进时间/, /重\s*开/]) expect(screen.queryByRole("button", { name })).toBeNull();
    expect(screen.queryByLabelText("状态")).toBeNull();
    expect(screen.getByText("还没有负责人，领取后才能跟进。")).toBeTruthy();
  });

  it("四态：加载失败可重试；加载中有提示；404 回列表", async () => {
    let hit: Hit = err(500, "COMMON_INTERNAL", "boom");
    stub(SALES, (m, p) => (isDetail(m, p) ? hit : undefined));
    openDetail();
    expect(screen.getByLabelText("加载中")).toBeTruthy();
    expect(await screen.findByText("加载失败")).toBeTruthy();
    hit = { body: detail({ inquiries: [], timeline: [] }) };
    fireEvent.click(screen.getByRole("button", { name: /重\s*试/ }));
    expect(await screen.findByText("没有询盘内容")).toBeTruthy();
    expect(screen.getByText("还没有记录")).toBeTruthy();
    expect(screen.getByText("还没有报价")).toBeTruthy();
    cleanup();
    hit = GONE;
    openDetail();
    expect(await screen.findByText("列表页")).toBeTruthy();
    expect(screen.getAllByText("商机不存在，或已被领取、转走").length).toBeGreaterThan(0);
  });

  it("领取抢输（404）：提示已被领取并回列表", async () => {
    withDetail(SALES, { owner: null, actions: ["CLAIM"], targets: [] }, (m, p) => (m === "POST" && p.endsWith("/claim") ? GONE : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: /领\s*取/ }));
    expect(await screen.findByText("列表页")).toBeTruthy();
    expect(screen.getByText("已被其他人领取")).toBeTruthy();
  });

  it("改为丢单：原因必填，带打开时的版本号", async () => {
    withDetail(SALES, {}, (m, p) => (m === "POST" && p.endsWith("/status") ? { body: { opportunityNo: NO } } : undefined));
    openDetail();
    await screen.findByLabelText("状态");
    await pick("状态", "已丢单");
    const dialog = await lastDialog();
    const ok = within(dialog).getByRole("button", { name: /确认修改$/ }) as HTMLButtonElement;
    expect(ok.disabled).toBe(true);
    fireEvent.change(within(dialog).getByLabelText("原因"), { target: { value: "价格太高" } });
    fireEvent.click(ok);
    await waitFor(() => expect(posts("/status")[0]?.body).toEqual({ version: 4, status: "LOST", reason: "价格太高" }));
    // 写接口只回号：成功后重新取详情
    await waitFor(() => expect(calls.filter((c) => isDetail(c.method, c.path)).length).toBe(2));
  });

  it("409：提示刷新并保留输入，刷新后用新版本再提交", async () => {
    let version = 4;
    withDetail(SALES, {}, (m, p, b) => {
      if (isDetail(m, p)) return { body: detail({ version }) };
      if (m === "POST" && p.endsWith("/status")) {
        if ((b as { version: number }).version === 4) {
          version = 5;
          return CONFLICT;
        }
        return { body: { opportunityNo: NO } };
      }
      return undefined;
    });
    openDetail();
    await screen.findByLabelText("状态");
    await pick("状态", "无效");
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("原因"), { target: { value: "重复" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确认修改$/ }));
    expect(await within(dialog).findByText("内容已被他人修改，刷新后重试")).toBeTruthy();
    expect((within(dialog).getByRole("button", { name: /确认修改$/ }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(within(dialog).getByRole("button", { name: /刷\s*新/ }));
    await waitFor(() => expect((within(dialog).getByRole("button", { name: /确认修改$/ }) as HTMLButtonElement).disabled).toBe(false));
    expect((within(dialog).getByLabelText("原因") as HTMLTextAreaElement).value).toBe("重复");
    fireEvent.click(within(dialog).getByRole("button", { name: /确认修改$/ }));
    await waitFor(() => expect(posts("/status").at(-1)?.body).toEqual({ version: 5, status: "INVALID", reason: "重复" }));
  });

  it("422 显示后端文案，弹窗不关", async () => {
    withDetail(SALES, {}, (m, p) => (m === "POST" && p.endsWith("/status") ? err(422, "B2B_ACTION_NOT_ALLOWED", "当前状态下不能做这个操作。") : undefined));
    openDetail();
    await screen.findByLabelText("状态");
    await pick("状态", "已报价");
    fireEvent.click(within(await lastDialog()).getByRole("button", { name: /确认修改$/ }));
    expect(await screen.findByText("当前状态下不能做这个操作。")).toBeTruthy();
    expect(within(await lastDialog()).getByRole("button", { name: /确认修改$/ })).toBeTruthy();
  });

  it("记备注：有输入关闭要确认；提交时已被转走则保留输入并给返回按钮", async () => {
    withDetail(SALES, {}, (m, p) => (m === "POST" && p.endsWith("/notes") ? GONE : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: /记备注/ }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("备注内容"), { target: { value: "很长的备注" } });
    fireEvent.click(document.querySelector(".ant-modal-close")!);
    expect((await screen.findAllByText("有未保存的修改，确定放弃？")).length).toBeGreaterThan(0);
    fireEvent.click(screen.getAllByRole("button", { name: /继续编辑/ }).at(-1)!);
    fireEvent.click(within(dialog).getByRole("button", { name: /保存备注$/ }));
    expect(await within(dialog).findByText(/已不可见/)).toBeTruthy();
    expect((within(dialog).getByLabelText("备注内容") as HTMLTextAreaElement).value).toBe("很长的备注");
    expect(posts("/notes")[0]!.body).toEqual({ text: "很长的备注" });
    fireEvent.click(within(dialog).getByRole("button", { name: /返回列表/ }));
    expect(await screen.findByText("列表页")).toBeTruthy();
  });

  it("定跟进时间：本机时间换成 ISO；清空即清除（null）", async () => {
    withDetail(SALES, { nextFollowAt: "2027-01-05T08:00:00Z" }, (m, p) => (m === "POST" && p.endsWith("/follow-up") ? { body: { opportunityNo: NO } } : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: /定跟进时间/ }));
    let dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("下次跟进时间"), { target: { value: "2027-02-01T09:30" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "保存跟进时间" }));
    await waitFor(() => expect(posts("/follow-up")[0]?.body).toEqual({ version: 4, nextFollowAt: new Date("2027-02-01T09:30").toISOString() }));
    await waitFor(() => expect(screen.getByRole("button", { name: /定跟进时间/ })).toBeTruthy());
    fireEvent.click(screen.getByRole("button", { name: /定跟进时间/ }));
    dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("下次跟进时间"), { target: { value: "" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "清除跟进时间" }));
    await waitFor(() => expect(posts("/follow-up")[1]?.body).toEqual({ version: 4, nextFollowAt: null }));
  });

  it("转交：业务员转出后回列表（不再取详情）；主管留在页面", async () => {
    const h: typeof handler = (m, p) => (m === "POST" && p.endsWith("/transfer") ? { body: { opportunityNo: NO } } : undefined);
    withDetail(SALES, {}, h);
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: /转\s*交/ }));
    await waitFor(() => expect(calls.some((c) => c.path === `${B}/assignable-staff`)).toBe(true));
    await pick("转交给", "Tom", await lastDialog());
    fireEvent.click(within(await lastDialog()).getByRole("button", { name: /确认转交$/ }));
    expect(await screen.findByText("列表页")).toBeTruthy();
    expect(posts("/transfer")[0]!.body).toEqual({ version: 4, staffId: "3" });
    expect(calls.filter((c) => isDetail(c.method, c.path))).toHaveLength(1);
    cleanup();
    calls.length = 0;
    withDetail(LEAD, {}, h);
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: /转\s*交/ }));
    await pick("转交给", "Lee（主管）", await lastDialog());
    fireEvent.click(within(await lastDialog()).getByRole("button", { name: /确认转交$/ }));
    await waitFor(() => expect(calls.filter((c) => isDetail(c.method, c.path))).toHaveLength(2));
    expect(screen.queryByText("列表页")).toBeNull();
  });

  it("查看联系方式：理由必填，显示明文与差异，可隐藏；没有 b2b:contact 不显示", async () => {
    withDetail(SALES, {}, (m, p) =>
      m === "POST" && p.endsWith("/contact/reveal")
        ? { body: { contactId: "61", name: "Jane Doe", email: "jane@acme.test", phone: "+1 555", company: "Acme Gifts", diffs: { "IQ-0001": { company: "Other LLC" } } } }
        : undefined,
    );
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "查看联系方式" }));
    const dialog = await lastDialog();
    const ok = within(dialog).getByRole("button", { name: "确认查看" }) as HTMLButtonElement;
    expect(ok.disabled).toBe(true);
    fireEvent.change(within(dialog).getByLabelText("查看理由"), { target: { value: "回访报价" } });
    fireEvent.click(ok);
    expect(await screen.findByText("jane@acme.test")).toBeTruthy();
    expect(posts("/contact/reveal")[0]!.body).toEqual({ contactId: "61", reason: "回访报价" });
    expect(screen.getByText("询盘 IQ-0001 里填写的：公司 Other LLC")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /隐\s*藏/ }));
    expect(screen.queryByText("jane@acme.test")).toBeNull();
    expect(screen.getByText("j***@acme.test")).toBeTruthy();
    cleanup();
    withDetail(["b2b:opportunity"]);
    openDetail();
    await screen.findByText("j***@acme.test");
    expect(screen.queryByRole("button", { name: "查看联系方式" })).toBeNull();
  });

  it("附件下载：走接口取内容；失败提示", async () => {
    const click = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});
    let hit: Hit = { raw: "pdf" };
    withDetail(SALES, {}, (_m, p) => (p.includes("/attachments/77") ? hit : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "下载 logo.pdf" }));
    await waitFor(() => expect(click).toHaveBeenCalledTimes(1));
    hit = GONE;
    fireEvent.click(screen.getByRole("button", { name: "下载 logo.pdf" }));
    expect(await screen.findByText("附件不存在或已删除")).toBeTruthy();
    hit = err(429, "COMMON_RATE_LIMITED", "操作太频繁，请稍后再试。");
    fireEvent.click(screen.getByRole("button", { name: "下载 logo.pdf" }));
    expect(await screen.findByText("操作太频繁，请稍后再试。")).toBeTruthy();
  });

  it("已关闭：主管可重开（走 /reopen），没有状态下拉；显示关闭原因", async () => {
    withDetail(LEAD, { status: "LOST", closeReason: "预算取消", actions: ["NOTE", "REOPEN"], targets: [] }, (m, p) => (m === "POST" && p.endsWith("/reopen") ? { body: { opportunityNo: NO } } : undefined));
    openDetail();
    expect(await screen.findByText("关闭原因：预算取消")).toBeTruthy();
    expect(screen.queryByLabelText("状态")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: /重\s*开/ }));
    fireEvent.click(within(await lastDialog()).getByRole("button", { name: /重\s*开/ }));
    await waitFor(() => expect(posts("/reopen")[0]?.body).toEqual({ version: 4 }));
  });

  it("可疑重复与合并（主管）：已成交的不能选；填错商机号 404 留在弹窗；两边都有草稿显示后端文案", async () => {
    let hit: Hit = GONE;
    withDetail(
      LEAD,
      {
        actions: [...ALL_ACTIONS, "MERGE"],
        duplicates: [
          { opportunityNo: "OP-DUP00001", company: "Acme", status: "NEW", sameContact: true, createdAt: "2026-11-20T00:00:00Z" },
          { opportunityNo: "OP-DUP00002", company: "Acme", status: "WON", sameContact: false, createdAt: "2026-11-20T00:00:00Z" },
        ],
      },
      (m, p) => (m === "POST" && p.endsWith("/merge") ? hit : undefined),
    );
    openDetail();
    expect(((await screen.findByRole("button", { name: "合并 OP-DUP00002 到本条" })) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(screen.getByRole("button", { name: "合并 OP-DUP00001 到本条" }));
    const dialog = await lastDialog();
    expect((within(dialog).getByLabelText("被合并的商机号") as HTMLInputElement).value).toBe("OP-DUP00001");
    fireEvent.click(within(dialog).getByRole("button", { name: /确认合并$/ }));
    expect(await within(dialog).findByText("找不到要合并的商机，请核对商机号")).toBeTruthy();
    expect(screen.queryByText("列表页")).toBeNull();
    hit = err(409, "B2B_QUOTE_DRAFT_EXISTS", "该商机已有一份草稿报价，请先修改或发送它。");
    fireEvent.click(within(dialog).getByRole("button", { name: /确认合并$/ }));
    expect(await within(dialog).findByText("该商机已有一份草稿报价，请先修改或发送它。")).toBeTruthy();
    hit = { body: { opportunityNo: NO } };
    fireEvent.click(within(dialog).getByRole("button", { name: /确认合并$/ }));
    expect(await screen.findByText("已合并")).toBeTruthy();
    expect(posts("/merge").at(-1)!.body).toEqual({ version: 4, sourceNo: "OP-DUP00001" });
  });

  it("合并提交 404 且当前商机也看不到了：回列表", async () => {
    let lost = false;
    withDetail(LEAD, { actions: ["MERGE"], duplicates: [{ opportunityNo: "OP-DUP00001", status: "NEW", sameContact: true, createdAt: "2026-11-20T00:00:00Z" }] }, (m, p) => {
      if (m === "POST" && p.endsWith("/merge")) {
        lost = true;
        return GONE;
      }
      return isDetail(m, p) && lost ? GONE : undefined;
    });
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "合并 OP-DUP00001 到本条" }));
    fireEvent.click(within(await lastDialog()).getByRole("button", { name: /确认合并$/ }));
    expect(await screen.findByText("列表页")).toBeTruthy();
  });

  it("已被合并：横幅链到保留的一条，没有任何动作", async () => {
    withDetail(LEAD, { status: "INVALID", mergedInto: "OP-KEEP0001", actions: [], targets: [] });
    openDetail();
    const link = (await screen.findByText("OP-KEEP0001")) as HTMLAnchorElement;
    expect(link.getAttribute("href")).toBe("/b2b/opportunities/OP-KEEP0001");
    // 看明文去保留的一条（后端对被合并的一律 404）
    expect(screen.queryByRole("button", { name: "查看联系方式" })).toBeNull();
    for (const name of [/转\s*交/, /记备注/, /写报价/, /领\s*取/]) expect(screen.queryByRole("button", { name })).toBeNull();
  });

  it("匿名化强确认：理由与商机号都对才能点；附件没删完提示稍后；409 可重试", async () => {
    let hit: Hit = err(409, "B2B_CONFLICT", "内容已被他人修改，请刷新后重试。");
    withDetail(LEAD, {}, (m, p) => (m === "POST" && p === `${B}/contacts/61/anonymize` ? hit : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: /匿名化/ }));
    const dialog = await lastDialog();
    const ok = within(dialog).getByRole("button", { name: /永久匿名化$/ }) as HTMLButtonElement;
    fireEvent.change(within(dialog).getByLabelText("匿名化理由"), { target: { value: "删除请求" } });
    fireEvent.change(within(dialog).getByLabelText("输入商机号确认"), { target: { value: "OP-WRONG" } });
    expect(ok.disabled).toBe(true);
    fireEvent.change(within(dialog).getByLabelText("输入商机号确认"), { target: { value: NO } });
    fireEvent.click(ok);
    expect(await within(dialog).findByText("内容已被他人修改，请刷新后重试。")).toBeTruthy();
    expect(ok.disabled).toBe(false);
    hit = { body: { contactId: "61", alreadyAnonymized: false, opportunities: 2, inquiries: 3, attachments: 1, filesPending: 1 } };
    fireEvent.click(ok);
    expect(await screen.findByText("已匿名化：涉及商机 2 条、询盘 3 条、附件 1 个")).toBeTruthy();
    expect((await screen.findAllByText("附件稍后删除")).length).toBeGreaterThan(0);
    expect(posts("/anonymize")[0]!.body).toEqual({ reason: "删除请求" });
  });

  it("已匿名化的联系人：不再给查看与匿名化", async () => {
    withDetail(LEAD, { contacts: [contact({ anonymized: true, name: "", email: "" })] });
    openDetail();
    expect(await screen.findByText("已匿名化")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "查看联系方式" })).toBeNull();
    expect(screen.queryByRole("button", { name: /匿名化/ })).toBeNull();
    expect(screen.queryByText("邮箱未验证")).toBeNull();
  });
});

describe("明文与未保存提醒", () => {
  const reveal: typeof handler = (m, p) =>
    m === "POST" && p.endsWith("/contact/reveal")
      ? { body: { contactId: "61", name: "Jane Doe", email: "jane@acme.test", diffs: {} } }
      : m === "POST" && p.endsWith("/anonymize")
        ? { body: { contactId: "61", alreadyAnonymized: false, opportunities: 1, inquiries: 1, attachments: 0, filesPending: 0 } }
        : undefined;
  const show = async () => {
    fireEvent.click(await screen.findByRole("button", { name: "查看联系方式" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("查看理由"), { target: { value: "回访" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确认查看$/ }));
    await screen.findByText("jane@acme.test");
  };
  const hidden = (v: boolean) => {
    Object.defineProperty(document, "hidden", { value: v, configurable: true });
    fireEvent(document, new Event("visibilitychange"));
  };
  afterEach(() => {
    vi.useRealTimers();
    Object.defineProperty(document, "hidden", { value: false, configurable: true });
  });

  it("匿名化成功后立刻收起明文（不等详情刷新）", async () => {
    let first = true;
    withDetail(LEAD, {}, (m, p, b, h) => {
      if (isDetail(m, p) && !first) return err(500, "COMMON_INTERNAL", "boom");
      if (isDetail(m, p)) first = false;
      return reveal(m, p, b, h);
    });
    openDetail();
    await show();
    fireEvent.click(screen.getByRole("button", { name: /^匿名化$/ }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("匿名化理由"), { target: { value: "删除请求" } });
    fireEvent.change(within(dialog).getByLabelText("输入商机号确认"), { target: { value: NO } });
    fireEvent.click(within(dialog).getByRole("button", { name: /永久匿名化$/ }));
    await waitFor(() => expect(screen.queryByText("jane@acme.test")).toBeNull());
  });

  it("页面隐藏满 10 分钟收起明文；不到 10 分钟回来不收", async () => {
    withDetail(SALES, {}, reveal);
    openDetail();
    await show();
    vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout", "Date"] });
    act(() => hidden(true));
    act(() => void vi.advanceTimersByTime(9 * 60_000));
    act(() => hidden(false));
    act(() => void vi.advanceTimersByTime(5 * 60_000));
    expect(screen.getByText("jane@acme.test")).toBeTruthy();
    act(() => hidden(true));
    act(() => void vi.advanceTimersByTime(10 * 60_000));
    expect(screen.queryByText("jane@acme.test")).toBeNull();
  });

  it("后台标签页定时器没跑：回到前台按经过时间补判", async () => {
    withDetail(SALES, {}, reveal);
    openDetail();
    await show();
    vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout", "Date"] });
    act(() => hidden(true));
    vi.setSystemTime(Date.now() + 11 * 60_000);
    expect(screen.getByText("jane@acme.test")).toBeTruthy();
    act(() => hidden(false));
    expect(screen.queryByText("jane@acme.test")).toBeNull();
  });

  it("填了查看理由，关闭要确认", async () => {
    withDetail(SALES, {}, reveal);
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "查看联系方式" }));
    fireEvent.change(within(await lastDialog()).getByLabelText("查看理由"), { target: { value: "x" } });
    fireEvent.click(document.querySelector(".ant-modal-close")!);
    expect((await screen.findAllByText("有未保存的修改，确定放弃？")).length).toBeGreaterThan(0);
  });

  it("手工建、备注有输入时刷新页面由浏览器提醒，没输入不提醒", async () => {
    const leaving = () => {
      const e = new Event("beforeunload", { cancelable: true });
      window.dispatchEvent(e);
      return e.defaultPrevented;
    };
    withDetail(SALES);
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: /记备注/ }));
    const box = within(await lastDialog()).getByLabelText("备注内容");
    expect(leaving()).toBe(false);
    fireEvent.change(box, { target: { value: "x" } });
    expect(leaving()).toBe(true);
    cleanup();
    expect(leaving()).toBe(false);
    stub(["b2b:opportunity"], (m, p) => (isList(m, p) ? page([]) : undefined));
    renderPage(<OpportunitiesPage />, "/b2b/opportunities");
    await clickReady(/手工建商机/);
    fireEvent.change(await screen.findByLabelText("公司", { selector: "input" }), { target: { value: "A" } });
    expect(leaving()).toBe(true);
  });

  it("幂等签名只留指纹，不含内容原文；内容变了指纹就变", () => {
    const a = fingerprint(JSON.stringify({ email: "jane@acme.test" }));
    expect(a).not.toContain("jane");
    expect(a).toBe(fingerprint(JSON.stringify({ email: "jane@acme.test" })));
    expect(a).not.toBe(fingerprint(JSON.stringify({ email: "jane@acme.tesu" })));
  });
});

describe("报价", () => {
  const draft = (over: Record<string, unknown> = {}) => ({
    quoteNo: "QT-0001",
    versionNo: 1,
    version: 7,
    opportunityNo: NO,
    contactId: "61",
    sent: false,
    editable: true,
    total: { amount: "12.50", currency: "USD" },
    tradeTerms: "FOB",
    validUntil: "2999-01-01",
    language: "en",
    lines: [{ listingId: "5", refNo: "VS-GC-101", title: "Badge", quantity: 10, unit: "pcs", unitPrice: "1.25", lineTotal: { amount: "12.50", currency: "USD" } }],
    ...over,
  });
  const locked = (over: Record<string, unknown> = {}) => draft({ sent: true, editable: false, version: 8, sentAt: "2026-11-24T12:00:00Z", ...over });
  function stubWindow() {
    const replace = vi.fn();
    const close = vi.fn();
    const open = vi.fn(() => ({ opener: window, location: { replace }, close }));
    vi.stubGlobal("open", open);
    return { open, replace, close };
  }
  const button = (name: RegExp | string) => screen.getByRole("button", { name }) as HTMLButtonElement;

  it("预估金额按定点整数算：0.085 × 3 = 0.26（HALF_UP），不合规给 —", () => {
    expect(lineCents("0.085", 3)).toBe(26n);
    expect(lineCents("0.0001", 49)).toBe(0n);
    expect(lineCents("0.0001", 50)).toBe(1n);
    expect(lineCents("1000000", 1_000_000_000)).toBe(100_000_000_000_000_000n);
    for (const [p, n] of [["1.00001", 1], ["1e3", 1], ["-1", 1], ["1000000.01", 1], ["1", 0], ["1", 1.5], ["", 1]] as const) expect(lineCents(p, n)).toBeUndefined();
    expect(totalCents([{ unitPrice: "0.085", quantity: 3 }, { unitPrice: "1", quantity: 1 }])).toBe(126n);
    expect(formatCents(123456n)).toBe("$1,234.56");
    expect(formatCents(undefined)).toBe("—");
  });

  it("新建：带出询盘商品，保存前不能预览与发送；保存后重新取详情", async () => {
    withDetail(SALES, {}, (m, p) => (m === "POST" && p.endsWith("/quotes") ? { body: draft() } : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: /写报价/ }));
    expect(((await screen.findByLabelText("第 1 行品名")) as HTMLInputElement).value).toBe("Badge");
    expect(screen.queryByRole("button", { name: /预览 PDF/ })).toBeNull();
    expect(screen.queryByRole("button", { name: "发送给买家" })).toBeNull();
    fireEvent.change(screen.getByLabelText("第 1 行数量"), { target: { value: "10" } });
    fireEvent.change(screen.getByLabelText("第 1 行单价"), { target: { value: "1.25555" } });
    fireEvent.click(button(/保存草稿$/));
    expect(await screen.findByText("单价须为 0–1000000，最多 4 位小数")).toBeTruthy();
    expect(posts("/quotes")).toHaveLength(0);
    fireEvent.change(screen.getByLabelText("第 1 行单价"), { target: { value: "1.25" } });
    await waitFor(() => expect(screen.getByTestId("quote-line-total-1").textContent).toBe("$12.50"));
    expect(screen.getByTestId("quote-total").textContent).toBe("预估总计：$12.50");
    expect(screen.getByText(/以系统计算为准/)).toBeTruthy();
    fireEvent.click(button(/保存草稿$/));
    await waitFor(() => expect(posts("/quotes")).toHaveLength(1));
    expect(posts("/quotes")[0]!.body).toEqual({ contactId: "61", currency: "USD", lines: [{ refNo: "VS-GC-101", title: "Badge", quantity: 10, unitPrice: "1.25" }] });
    await waitFor(() => expect(button(/发送给买家$/).disabled).toBe(false));
    await waitFor(() => expect(calls.filter((c) => isDetail(c.method, c.path)).length).toBe(2));
  });

  it("低于底价（b2b-#44）：已保存的单价低于底价时提示，不显示底价数值；改价后提示消失", async () => {
    const below = draft({ lines: [{ ...draft().lines[0], belowFloor: true }] });
    withDetail(SALES, { quotes: [below] });
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "继续写报价" }));
    expect(await screen.findByTestId("quote-line-below-floor-1")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("第 1 行单价"), { target: { value: "9.99" } });
    await waitFor(() => expect(screen.queryByTestId("quote-line-below-floor-1")).toBeNull());
  });

  it("草稿：有未保存修改时预览、发送置灰；预览直接打开接口地址（新窗口）", async () => {
    const { open, replace } = stubWindow();
    withDetail(SALES, { quotes: [draft()] }, (m, p) => (m === "GET" && p.endsWith("/pdf") ? { raw: "%PDF" } : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "继续写报价" }));
    await screen.findByLabelText("第 1 行品名");
    fireEvent.click(button("预览 PDF"));
    expect(open).toHaveBeenCalledTimes(1);
    await waitFor(() => expect(replace).toHaveBeenCalledWith(`${B}/opportunities/${NO}/quotes/QT-0001/pdf`));
    fireEvent.change(screen.getByLabelText("第 1 行品名"), { target: { value: "Badge 2" } });
    await waitFor(() => expect(button("预览 PDF").disabled).toBe(true));
    expect(button(/发送给买家$/).disabled).toBe(true);
    fireEvent.click(document.querySelector(".ant-drawer-close")!);
    expect((await screen.findAllByText("有未保存的修改，确定放弃？")).length).toBeGreaterThan(0);
  });

  it("发送：二次确认（收件人、未验证提示），只带版本号；发送后只读并可基于此新建版本", async () => {
    let quotes = [draft()];
    withDetail(SALES, {}, (m, p) => {
      if (isDetail(m, p)) return { body: detail({ quotes }) };
      if (m === "POST" && p.endsWith("/send")) {
        quotes = [locked()];
        return { body: locked() };
      }
      if (m === "POST" && p.endsWith("/quotes")) return { body: draft({ quoteNo: "QT-0002", versionNo: 2, version: 0 }) };
      return undefined;
    });
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "编辑 QT-0001" }));
    await screen.findByLabelText("第 1 行品名");
    fireEvent.click(button(/发送给买家$/));
    expect((await screen.findAllByText(/j\*\*\*@acme\.test；QT-0001 第 1 版，总计 \$12\.50/)).length).toBeGreaterThan(0);
    expect(screen.getAllByText(/邮箱还没验证/).length).toBeGreaterThan(0);
    expect(posts("/send")).toHaveLength(0);
    fireEvent.click(screen.getAllByRole("button", { name: "确认发送" }).at(-1)!);
    expect(await screen.findByText("已发送，已锁定")).toBeTruthy();
    expect(posts("/send")[0]!.body).toEqual({ version: 7 });
    expect(screen.queryByLabelText("第 1 行品名")).toBeNull();
    expect(screen.queryByRole("button", { name: /保存草稿$/ })).toBeNull();
    await waitFor(() => expect(button("基于此新建版本").disabled).toBe(false));
    fireEvent.click(button("基于此新建版本"));
    expect(((await screen.findByLabelText("第 1 行单价")) as HTMLInputElement).value).toBe("1.25");
    fireEvent.click(button(/保存草稿$/));
    await waitFor(() => expect(posts("/quotes")).toHaveLength(1));
    expect(posts("/quotes")[0]!.body).toMatchObject({ contactId: "61", tradeTerms: "FOB", validUntil: "2999-01-01", lines: [{ listingId: "5", quantity: 10 }] });
  });

  it("已有草稿时锁定版本的“基于此新建版本”置灰；过期的有效期不带到新版本", async () => {
    withDetail(SALES, { quotes: [draft({ quoteNo: "QT-0002", versionNo: 2 }), locked()] });
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "查看 QT-0001" }));
    expect((await screen.findByRole("button", { name: "基于此新建版本" }) as HTMLButtonElement).disabled).toBe(true);
    cleanup();
    withDetail(SALES, { quotes: [locked({ validUntil: "2020-01-01" })] });
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "查看 QT-0001" }));
    fireEvent.click(await screen.findByRole("button", { name: "基于此新建版本" }));
    expect(((await screen.findByLabelText("有效期至")) as HTMLInputElement).value).toBe("");
  });

  it("发送缺内容（422）：列出缺的字段", async () => {
    withDetail(SALES, { quotes: [draft()] }, (m, p) => (m === "POST" && p.endsWith("/send") ? err(422, "B2B_QUOTE_INCOMPLETE", "报价内容不完整，补全后才能发送。", { fields: ["tradeTerms", "validUntil"] }) : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "继续写报价" }));
    await screen.findByLabelText("第 1 行品名");
    fireEvent.click(button(/发送给买家$/));
    await screen.findAllByRole("button", { name: "确认发送" });
    fireEvent.click(screen.getAllByRole("button", { name: "确认发送" }).at(-1)!);
    expect(await screen.findByText("报价内容不完整，补全后才能发送。")).toBeTruthy();
    expect(screen.getByText("还缺：贸易术语、有效期（不能早于今天，美西时间）")).toBeTruthy();
  });

  it("保存冲突：保留输入，载入最新后用新版本；已被别人发送（LOCKED）载入后只读", async () => {
    let code = "B2B_CONFLICT";
    let latest: unknown = draft({ version: 9, tradeTerms: "CIF" });
    withDetail(SALES, { quotes: [draft()] }, (m, p) => {
      if (m === "PUT") return err(409, code, "报价已发送，不能再改，请新建版本。");
      if (m === "GET" && p.endsWith("/quotes")) return { body: [latest] };
      return undefined;
    });
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "继续写报价" }));
    fireEvent.change(await screen.findByLabelText("第 1 行品名"), { target: { value: "我的改动" } });
    fireEvent.click(button(/保存草稿$/));
    expect(await screen.findByText("内容已被他人修改，刷新后重试")).toBeTruthy();
    expect((screen.getByLabelText("第 1 行品名") as HTMLInputElement).value).toBe("我的改动");
    expect(calls.find((c) => c.method === "PUT")!.body).toMatchObject({ version: 7, contactId: "61" });
    fireEvent.click(button(/加载最新/));
    await waitFor(() => expect((screen.getByLabelText("第 1 行品名") as HTMLInputElement).value).toBe("Badge"));
    code = "B2B_QUOTE_LOCKED";
    latest = locked();
    fireEvent.change(screen.getByLabelText("第 1 行品名"), { target: { value: "再改" } });
    fireEvent.click(button(/保存草稿$/));
    expect(await screen.findByText("报价已发送，不能再改，请新建版本。")).toBeTruthy();
    expect(calls.filter((c) => c.method === "PUT").at(-1)!.body).toMatchObject({ version: 9 });
    fireEvent.click(button(/加载最新/));
    expect(await screen.findByText("已发送，已锁定")).toBeTruthy();
  });

  it("建草稿时别人已建（DRAFT_EXISTS）：显示后端文案，可打开已有草稿", async () => {
    withDetail(SALES, {}, (m, p) => {
      if (m === "POST" && p.endsWith("/quotes")) return err(409, "B2B_QUOTE_DRAFT_EXISTS", "该商机已有一份草稿报价，请先修改或发送它。");
      if (m === "GET" && p.endsWith("/quotes")) return { body: [draft({ lines: [] })] };
      return undefined;
    });
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: /写报价/ }));
    fireEvent.change(await screen.findByLabelText("第 1 行数量"), { target: { value: "1" } });
    fireEvent.change(screen.getByLabelText("第 1 行单价"), { target: { value: "1" } });
    fireEvent.click(button(/保存草稿$/));
    expect(await screen.findByText("该商机已有一份草稿报价，请先修改或发送它。")).toBeTruthy();
    fireEvent.click(button(/打开已有草稿/));
    expect(await screen.findByText("报价 QT-0001 第 1 版")).toBeTruthy();
    await waitFor(() => expect(screen.queryByLabelText("第 1 行品名")).toBeNull());
  });

  it("字段错误（400 details.field）落到对应单元格；商机被转走时保留输入并给返回按钮", async () => {
    let hit: Hit = err(400, "COMMON_INVALID_ARGUMENT", "字段不合规：lines[0].unitPrice", { field: "lines[0].unitPrice" });
    withDetail(SALES, { quotes: [draft()] }, (m, p) => (m === "PUT" ? hit : isDetail(m, p) && hit === GONE ? GONE : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "继续写报价" }));
    fireEvent.change(await screen.findByLabelText("第 1 行品名"), { target: { value: "X" } });
    fireEvent.click(button(/保存草稿$/));
    await waitFor(() => expect(screen.getAllByText("字段不合规：lines[0].unitPrice")).toHaveLength(2));
    hit = GONE;
    fireEvent.change(screen.getByLabelText("第 1 行单价"), { target: { value: "2" } });
    fireEvent.click(button(/保存草稿$/));
    expect(await screen.findByText(/已不可见/)).toBeTruthy();
    expect((screen.getByLabelText("第 1 行品名") as HTMLInputElement).value).toBe("X");
    fireEvent.click(screen.getByRole("button", { name: /返回列表/ }));
    expect(await screen.findByText("列表页")).toBeTruthy();
  });

  it("草稿可换收件人；收件人已匿名化的要重新选", async () => {
    withDetail(
      SALES,
      { contacts: [contact({ anonymized: true }), contact({ contactId: "62", primary: false, verified: true, name: "K***", email: "k***@acme.test" })], quotes: [draft()] },
      (m, _p, b) => (m === "PUT" ? { body: draft({ version: 8, contactId: (b as { contactId: string }).contactId }) } : undefined),
    );
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "继续写报价" }));
    await screen.findByLabelText("第 1 行品名");
    fireEvent.click(button(/保存草稿$/));
    expect(await screen.findByText("请选择收件联系人")).toBeTruthy();
    await pick("收件联系人", "K*** k***@acme.test");
    fireEvent.click(button(/保存草稿$/));
    await waitFor(() => expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({ contactId: "62", version: 7 }));
  });

  it("PDF 限流（429）：关掉新窗口并提示；窗口被拦也提示", async () => {
    const { close, replace } = stubWindow();
    withDetail(SALES, { quotes: [locked()] }, (_m, p) => (p.endsWith("/pdf") ? err(429, "COMMON_RATE_LIMITED", "操作太频繁，请稍后再试。") : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "预览 PDF QT-0001" }));
    expect(await screen.findByText("操作太频繁，请稍后再试。")).toBeTruthy();
    expect(close).toHaveBeenCalled();
    expect(replace).not.toHaveBeenCalled();
    vi.stubGlobal("open", vi.fn(() => null));
    fireEvent.click(screen.getByRole("button", { name: "预览 PDF QT-0001" }));
    expect(await screen.findByText(/新窗口被浏览器拦截/)).toBeTruthy();
  });

  it("保存时报价 404 但商机还在：提示报价已不存在，保留输入，可另存为新草稿", async () => {
    withDetail(SALES, { quotes: [draft()] }, (m, p) => (m === "PUT" ? GONE : m === "POST" && p.endsWith("/quotes") ? { body: draft({ quoteNo: "QT-0009" }) } : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "继续写报价" }));
    fireEvent.change(await screen.findByLabelText("第 1 行品名"), { target: { value: "我的改动" } });
    fireEvent.click(button(/保存草稿$/));
    expect(await screen.findByText(/这份报价已不存在/)).toBeTruthy();
    expect(screen.queryByText("列表页")).toBeNull();
    fireEvent.click(button("另存为新草稿"));
    expect((screen.getByLabelText("第 1 行品名") as HTMLInputElement).value).toBe("我的改动");
    fireEvent.click(button(/保存草稿$/));
    await waitFor(() => expect(posts("/quotes")).toHaveLength(1));
    const body = posts("/quotes")[0]!.body as { version?: number };
    expect(body).toMatchObject({ contactId: "61", lines: [{ title: "我的改动" }] });
    expect(body.version).toBeUndefined();
  });

  it("别的 404（接口不存在）不当成商机没了：显示文案", async () => {
    withDetail(SALES, { quotes: [draft()] }, (m) => (m === "PUT" ? err(404, "COMMON_NOT_FOUND", "没有这个接口") : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "继续写报价" }));
    fireEvent.change(await screen.findByLabelText("第 1 行品名"), { target: { value: "X" } });
    fireEvent.click(button(/保存草稿$/));
    expect(await screen.findByText("没有这个接口")).toBeTruthy();
    expect(screen.queryByText(/已不可见/)).toBeNull();
  });

  it("保存时收件人刚被匿名化（422）：清掉收件人并标在字段上，重新取详情", async () => {
    withDetail(SALES, { quotes: [draft()] }, (m) => (m === "PUT" ? err(422, "B2B_CONTACT_ANONYMIZED", "该联系人已匿名化。") : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "继续写报价" }));
    fireEvent.change(await screen.findByLabelText("第 1 行品名"), { target: { value: "X" } });
    fireEvent.click(button(/保存草稿$/));
    await waitFor(() => expect(screen.getAllByText("该联系人已匿名化。")).toHaveLength(2));
    await waitFor(() => expect(calls.filter((c) => isDetail(c.method, c.path)).length).toBe(2));
    fireEvent.click(button(/保存草稿$/));
    expect(await screen.findByText("请选择收件联系人")).toBeTruthy();
    expect(calls.filter((c) => c.method === "PUT")).toHaveLength(1);
  });

  it("删除草稿：确认后带版本号删除并关闭；已锁定的没有删除", async () => {
    withDetail(SALES, { quotes: [draft()] }, (m) => (m === "DELETE" ? { body: {} } : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "继续写报价" }));
    await screen.findByLabelText("第 1 行品名");
    fireEvent.click(button("删除草稿"));
    await screen.findAllByText("删除这份草稿？");
    expect(calls.some((c) => c.method === "DELETE")).toBe(false);
    fireEvent.click(screen.getAllByRole("button", { name: "删除草稿" }).at(-1)!);
    expect(await screen.findByText("草稿已删除")).toBeTruthy();
    expect(calls.find((c) => c.method === "DELETE")!.path).toBe(`${B}/opportunities/${NO}/quotes/QT-0001?version=7`);
    await waitFor(() => expect(screen.queryByLabelText("第 1 行品名")).toBeNull());
    cleanup();
    withDetail(SALES, { quotes: [locked()] });
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "查看 QT-0001" }));
    await screen.findByText("已发送，已锁定");
    expect(screen.queryByRole("button", { name: "删除草稿" })).toBeNull();
  });
});

describe("分派规则", () => {
  const rules = [
    { categoryId: "11", categoryName: { en: "Drinkware", zh: "水杯" }, categoryEnabled: true, staff: { id: "3", name: "Tom" }, staffActive: false },
    { categoryId: "12", categoryName: { en: "Party", zh: "派对" }, categoryEnabled: false, staff: null, staffActive: false },
  ];
  const staff = [{ id: "2", name: "Stella" }, { id: "4", name: "Lee", lead: true }];

  it("四态与标记：停用的人按轮转、停用的类目、未指定", async () => {
    let hit: Hit = err(500, "COMMON_INTERNAL", "boom");
    stub(LEAD, (_m, p) => (p === `${B}/assign-rules` ? hit : undefined));
    renderPage(<AssignRulesPage />);
    expect(document.querySelector(".ant-spin")).toBeTruthy();
    expect(await screen.findByText("加载失败")).toBeTruthy();
    hit = { body: [] };
    fireEvent.click(screen.getByRole("button", { name: /重\s*试/ }));
    expect(await screen.findByText("还没有展示类目")).toBeTruthy();
    cleanup();
    hit = { body: rules };
    renderPage(<AssignRulesPage />);
    expect(await screen.findByText("已停用，按轮转")).toBeTruthy();
    expect(screen.getByText("已停用")).toBeTruthy();
    expect(screen.getByText("未指定，按轮转")).toBeTruthy();
  });

  it("指定与清除；指定失败（员工不可分派）显示后端文案", async () => {
    let hit: Hit = err(422, "B2B_STAFF_NOT_ASSIGNABLE", "该员工已停用，或没有商机权限。");
    stub(LEAD, (m, p) => (m === "PUT" ? hit : m === "DELETE" ? { body: undefined, raw: "" } : p === `${B}/assign-rules` ? { body: rules } : p === `${B}/assignable-staff` ? { body: staff } : undefined));
    renderPage(<AssignRulesPage />);
    fireEvent.click(await screen.findByRole("button", { name: "指定 派对 的负责人" }));
    const dialog = await lastDialog();
    await waitFor(() => expect(calls.some((c) => c.path === `${B}/assignable-staff`)).toBe(true));
    await pick("默认负责人", "Lee（主管）", dialog);
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    expect(await screen.findByText("该员工已停用，或没有商机权限。")).toBeTruthy();
    hit = { body: rules[1] };
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.filter((c) => c.method === "PUT")).toHaveLength(2));
    expect(calls.find((c) => c.method === "PUT")).toMatchObject({ path: `${B}/assign-rules/12`, body: { staffId: "4" } });
    fireEvent.click(screen.getByRole("button", { name: "清除 水杯 的负责人" }));
    fireEvent.click(await screen.findByRole("button", { name: /确\s*认/ }));
    await waitFor(() => expect(calls.find((c) => c.method === "DELETE")?.path).toBe(`${B}/assign-rules/11`));
  });
});

describe("下载文件名", () => {
  it("优先 filename*，其次 filename，都没有用兜底名", () => {
    expect(fileNameOf("attachment; filename=\"x.pdf\"; filename*=UTF-8''%E5%9B%BE.pdf", "a")).toBe("图.pdf");
    expect(fileNameOf('attachment; filename="x.pdf"', "a")).toBe("x.pdf");
    expect(fileNameOf(null, "a")).toBe("a");
  });
});

describe("商机的原始对话（步 3 T12）", () => {
  const chat = (id: string, sessionNo: string, messageCount: number) => ({
    session: { id, sessionNo, status: "CLOSED", language: "en", createdAt: "2026-11-24T10:00:00Z", lastActivityAt: "2026-11-24T11:00:00Z", actions: [] },
    messageCount,
  });
  const say = (seq: number, text: string, sender = "BUYER") => ({ seq, sender, text, language: "en", translations: {}, createdAt: "2026-11-24T10:00:00Z" });
  const CHATS = `${B}/opportunities/${NO}/chats`;
  const CHAT_EVENT = { id: "20", type: "CHAT", actorType: "SYSTEM", refId: "8", meta: { action: "HANDOFF" }, createdAt: "2026-11-24T12:30:00Z" };
  const open = (permissions: string[], chats: Hit) => {
    stub(permissions, (m, p) => {
      if (isDetail(m, p)) return { body: detail({ timeline: [CHAT_EVENT] }) };
      if (p === CHATS) return chats;
      const id = p.match(/chats\/(\d+)\/transcript\?after=(\d+)$/);
      if (!id) return undefined;
      // 7 有 201 条，分两页取完
      const all = id[1] === "7" ? Array.from({ length: 201 }, (_, i) => say(i + 1, `seven ${i + 1}`)) : [say(1, "<b>eight</b>"), say(2, "系统", "SYSTEM")];
      return { body: { items: all.filter((x) => x.seq > Number(id[2])).slice(0, 200), session: chat(id[1], "x", 0).session } };
    });
    renderPage(<OpportunityDetail no={NO} />, `/b2b/opportunities/${NO}`, LIST_ROUTE);
  };

  it("按钮显示条数合计，打开最近的对话并取完各页；可换另一个对话；原文按纯文本显示", async () => {
    open(SALES, { body: [chat("7", "CS-7", 201), chat("8", "CS-8", 1)] });
    fireEvent.click(await screen.findByRole("button", { name: "查看原始对话 202 条" }));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("seven 201")).toBeTruthy();
    expect(within(drawer).getByText("seven 1")).toBeTruthy();
    const option = within(drawer).getByLabelText("选择对话");
    fireEvent.mouseDown(option.closest(".ant-select")!.querySelector(".ant-select-selector, .ant-select-content") ?? option);
    const items = await waitFor(() => {
      const found = Array.from(document.querySelectorAll(".ant-select-item-option")).filter((n) => n.textContent?.startsWith("CS-8"));
      if (!found.length) throw new Error("no option");
      return found;
    });
    fireEvent.click(items[items.length - 1]);
    expect(await within(drawer).findByText("<b>eight</b>")).toBeTruthy();
  });

  it("业务员没有聊天权限：能看原文，没有“接入聊天”", async () => {
    open(SALES, { body: [chat("7", "CS-7", 2)] });
    expect(await screen.findByRole("button", { name: "查看原始对话 2 条" })).toBeTruthy();
    expect(screen.queryByText("接入聊天")).toBeNull();
  });

  it("有聊天权限：接入聊天链到坐席台的最近会话", async () => {
    open([...SALES, "chat:agent"], { body: [chat("7", "CS-7", 2), chat("8", "CS-8", 1)] });
    const link = (await screen.findByRole("button", { name: "接入聊天" })).closest("a")!;
    await waitFor(() => expect(link.getAttribute("href")).toBe("/chat/desk?session=7"));
  });

  it("时间线的聊天事件点开就是那个对话", async () => {
    open(SALES, { body: [chat("7", "CS-7", 201), chat("8", "CS-8", 1)] });
    fireEvent.click(await screen.findByRole("button", { name: "查看对话" }));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("<b>eight</b>")).toBeTruthy();
    expect(within(drawer).queryByText("seven 1")).toBeNull();
  });

  it("时间线：每个对话只展开最新一版总结；点依据打开那个对话并滚到那一条", async () => {
    const scrolled: string[] = [];
    Element.prototype.scrollIntoView = function () {
      scrolled.push((this as HTMLElement).dataset.seq!);
    };
    const event = (id: string, versionNo: string) => ({ id, type: "CHAT_SUMMARY", actorType: "SYSTEM", refId: "8", meta: { versionNo, uptoSeq: "2" }, createdAt: "2026-11-24T12:31:00Z" });
    stub(SALES, (m, p) => {
      if (isDetail(m, p)) return { body: detail({ timeline: [event("31", "2"), CHAT_EVENT, event("30", "1")] }) };
      if (p === CHATS) return { body: [chat("8", "CS-8", 1)] };
      if (p === `${CHATS}/8/summaries`)
        return {
          body: {
            items: [
              { versionNo: 2, uptoSeq: 2, createdAt: "2026-11-24T12:31:00Z", items: "<i>pins</i>", quantity: "800", concerns: [], unresolved: [], aiAnswered: [], messageRefs: [1] },
              { versionNo: 1, uptoSeq: 1, createdAt: "2026-11-24T12:00:00Z", items: "pins", quantity: "500", concerns: [], unresolved: [], aiAnswered: [], messageRefs: [] },
            ],
          },
        };
      if (p.startsWith(`${CHATS}/8/transcript`)) return { body: { items: [say(1, "I need 800 pins")], session: chat("8", "CS-8", 1).session } };
      return undefined;
    });
    renderPage(<OpportunityDetail no={NO} />, `/b2b/opportunities/${NO}`, LIST_ROUTE);
    const card = await screen.findByTestId("chat-summary");
    expect(within(card).getByText("AI 生成，以原文为准")).toBeTruthy();
    expect(within(card).getByText("<i>pins</i>")).toBeTruthy();
    expect(within(card).getByText("800")).toBeTruthy();
    expect(screen.getByText("第 2 版，到第 2 条")).toBeTruthy();
    expect(screen.getByText("第 1 版，到第 2 条")).toBeTruthy();
    expect(calls.filter((c) => c.path === `${CHATS}/8/summaries`)).toHaveLength(1);
    fireEvent.click(within(card).getByRole("button", { name: "跳到第 1 条" }));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("I need 800 pins")).toBeTruthy();
    await waitFor(() => expect(scrolled).toContain("1"));
    expect(drawer.querySelector('[data-seq="1"]')?.getAttribute("data-highlighted")).toBe("true");
    Reflect.deleteProperty(Element.prototype, "scrollIntoView");
  });

  it("原始对话：切到译文才补译一次，再切不重复", async () => {
    let translated = 0;
    stub(SALES, (m, p) => {
      if (isDetail(m, p)) return { body: detail({ timeline: [] }) };
      if (p === CHATS) return { body: [chat("8", "CS-8", 1)] };
      if (m === "POST" && p === `${CHATS}/8/translate`) {
        translated += 1;
        return { body: { items: [{ ...say(1, "I need pins"), translations: { zh: "我要徽章" } }] } };
      }
      if (p.startsWith(`${CHATS}/8/transcript`)) return { body: { items: [say(1, "I need pins")], session: chat("8", "CS-8", 1).session } };
      return undefined;
    });
    renderPage(<OpportunityDetail no={NO} />, `/b2b/opportunities/${NO}`, LIST_ROUTE);
    fireEvent.click(await screen.findByRole("button", { name: "查看原始对话 1 条" }));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("I need pins")).toBeTruthy();
    expect(translated).toBe(0);
    fireEvent.click(within(drawer).getByText("译文"));
    expect(await within(drawer).findByText("我要徽章")).toBeTruthy();
    fireEvent.click(within(drawer).getByText("原文"));
    expect(within(drawer).queryByText("我要徽章")).toBeNull();
    fireEvent.click(within(drawer).getByText("译文"));
    expect(await within(drawer).findByText("我要徽章")).toBeTruthy();
    expect(translated).toBe(1);
  });

  it("没有关联对话不显示入口；取列表失败给重试", async () => {
    open(SALES, { body: [] });
    expect(await screen.findByText("时间线")).toBeTruthy();
    await waitFor(() => expect(calls.some((c) => c.path === CHATS)).toBe(true));
    expect(screen.queryByText(/查看原始对话/)).toBeNull();
    cleanup();
    open(SALES, err(500, "COMMON_INTERNAL", "系统异常"));
    expect(await screen.findByText("系统异常")).toBeTruthy();
  });
});
