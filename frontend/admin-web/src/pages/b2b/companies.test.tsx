import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, pick, renderPage } from "../../test-utils";
import { CompaniesPage } from "./CompaniesPage";
import { CompanyDetail } from "./CompanyDetail";
import { OpportunityDetail } from "./OpportunityDetail";
import { companyFilterOf, companyUrlParams } from "./companyApi";

const B = "/api/admin/v1/b2b";
const ID = "901";
const SALES = ["b2b:opportunity", "b2b:contact"];
const LEAD = ["b2b:opportunity", "b2b:opportunity-lead", "b2b:contact"];

const contact = (over: Record<string, unknown> = {}) => ({
  contactId: "61",
  version: 3,
  verified: true,
  anonymized: false,
  name: "J***",
  email: "j***@acme.test",
  phone: "***1234",
  market: "US",
  language: "en",
  lastActivityAt: "2026-11-24T10:05:00Z",
  opportunityNo: "OP-8K2F0001",
  editable: true,
  ...over,
});
const inquiry = (over: Record<string, unknown> = {}) => ({
  inquiryNo: "IQ-0001",
  opportunityNo: "OP-8K2F0001",
  contactId: "61",
  source: "FORM",
  type: "WHOLESALE",
  signedIn: false,
  diffFields: ["phone", "email"],
  adoptable: true,
  createdAt: "2026-11-24T10:05:00Z",
  ...over,
});
const detail = (over: Record<string, unknown> = {}) => ({
  companyId: ID,
  version: 2,
  name: "Acme Gifts",
  market: "US",
  website: "https://acme.example.com",
  scaleNote: "20 stores",
  anonymized: false,
  editable: true,
  createdAt: "2026-11-24T10:05:00Z",
  contacts: [contact()],
  opportunities: [{ opportunityNo: "OP-8K2F0001", status: "FOLLOWING", queue: "SALES", type: "WHOLESALE", owner: { id: "2", name: "Stella" }, market: "US", lastActivityAt: "2026-11-24T10:05:00Z", createdAt: "2026-11-24T10:05:00Z" }],
  inquiries: [inquiry()],
  ...over,
});
const row = (over: Record<string, unknown> = {}) => ({
  companyId: ID,
  name: "Acme Gifts",
  market: "US",
  website: "https://acme.example.com",
  scaleNote: "20 stores",
  contactCount: 2,
  opportunityCount: 3,
  lastActivityAt: "2026-11-24T10:05:00Z",
  version: 2,
  ...over,
});

type Hit = { status?: number; body?: unknown } | undefined;
function stub(permissions: string[], handler: (method: string, path: string, body: unknown, headers: Headers) => Hit) {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      const body = init?.body ? JSON.parse(String(init.body)) : undefined;
      calls.push({ method, path, body });
      const hit: Hit = path === "/api/admin/v1/session" ? { body: { staffId: "2", displayName: "Stella", permissions } } : handler(method, path, body, new Headers(init?.headers));
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status: hit?.status ?? (hit ? 200 : 404),
        headers: { "content-type": "application/json" },
      });
    }),
  );
}
const err = (status: number, code: string, message = code, details?: unknown): Hit => ({ status, body: { code, message, details } });
const isList = (m: string, p: string) => m === "GET" && p.startsWith(`${B}/companies?`);
const isDetail = (m: string, p: string) => m === "GET" && p === `${B}/companies/${ID}`;
const sent = (method: string, path: string) => calls.filter((c) => c.method === method && c.path === path);
const openDetail = () => renderPage(<CompanyDetail id={ID} />, `/b2b/companies/${ID}`, { "/b2b/companies": "列表页" });
const type = (root: HTMLElement, label: string, value: string) => fireEvent.change(within(root).getByLabelText(label), { target: { value } });
const ok = (root: HTMLElement, name: RegExp) => fireEvent.click(within(root).getByRole("button", { name }));

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe("采购商列表", () => {
  it("地址参数往返一致，发给接口为 true", async () => {
    const f = companyFilterOf(new URLSearchParams("keyword=acme&openOnly=1&page=-1&mine=x"));
    expect(f).toEqual({ keyword: "acme", market: undefined, openOnly: true, mine: false, page: 1 });
    expect(companyFilterOf(companyUrlParams(f))).toEqual(f);
    stub(SALES, (m, p) => (isList(m, p) ? { body: { items: [row()], total: 1 } } : undefined));
    renderPage(<CompaniesPage />, "/b2b/companies?keyword=acme&openOnly=1&page=2");
    expect((await screen.findByText("Acme Gifts")).getAttribute("href")).toBe(`/b2b/companies/${ID}`);
    expect(calls.find((c) => isList("GET", c.path))!.path).toBe(`${B}/companies?keyword=acme&openOnly=true&page=2&size=20`);
    fireEvent.click(screen.getByLabelText("有我负责的商机"));
    await waitFor(() => expect(calls.at(-1)!.path).toBe(`${B}/companies?keyword=acme&openOnly=true&mine=true&page=1&size=20`));
  });

  it("加载失败可重试；没有数据有空态；网站只把 http(s) 做成链接", async () => {
    let mode: "error" | "empty" | "data" = "error";
    stub(SALES, (m, p) => (isList(m, p) ? (mode === "error" ? err(500, "COMMON_INTERNAL") : { body: { items: mode === "data" ? [row({ website: "javascript:alert(1)" })] : [], total: 0 } }) : undefined));
    renderPage(<CompaniesPage />, "/b2b/companies");
    expect(await screen.findByText("加载失败")).toBeTruthy();
    mode = "empty";
    fireEvent.click(screen.getByRole("button", { name: /重\s*试/ }));
    expect(await screen.findByText("没有符合条件的采购商")).toBeTruthy();
    cleanup();
    mode = "data";
    renderPage(<CompaniesPage />, "/b2b/companies");
    expect((await screen.findByText("javascript:alert(1)")).closest("a")).toBeNull();
  });
});

describe("采购商详情", () => {
  it("业务员：能改公司与联系人、处理差异，没有更正邮箱与匿名化；商机、询盘都有链接", async () => {
    stub(SALES, (m, p) => (isDetail(m, p) ? { body: detail() } : undefined));
    openDetail();
    expect(await screen.findByRole("button", { name: "改公司资料" })).toBeTruthy();
    await screen.findByRole("button", { name: "处理差异 IQ-0001" });
    expect(screen.getByRole("button", { name: "更正联系人 J***" })).toBeTruthy();
    expect(screen.queryByRole("button", { name: /更正邮箱/ })).toBeNull();
    expect(screen.queryByRole("button", { name: /匿名化/ })).toBeNull();
    expect(screen.getByText("IQ-0001").getAttribute("href")).toBe("/b2b/opportunities/OP-8K2F0001");
    expect(screen.getAllByText("OP-8K2F0001")[0].getAttribute("href")).toBe("/b2b/opportunities/OP-8K2F0001");
    expect(screen.getByText("https://acme.example.com").getAttribute("rel")).toContain("noopener");
    expect(screen.getByText("邮箱已验证")).toBeTruthy();
  });

  it("只能查看：提示原因；没有 b2b:contact 的不能处理差异", async () => {
    stub(["b2b:opportunity"], (m, p) => (isDetail(m, p) ? { body: detail({ editable: false, contacts: [contact({ editable: false, verified: false })] }) } : undefined));
    openDetail();
    expect(await screen.findByText("只能查看：还没有自己负责的商机（先领取），或同事有进行中的商机（由主管改）。")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "改公司资料" })).toBeNull();
    expect(screen.queryByRole("button", { name: /更正联系人|处理差异/ })).toBeNull();
    expect(screen.getByText("邮箱未验证")).toBeTruthy();
  });

  it("看不到了回列表；加载失败留在页面可重试", async () => {
    stub(SALES, (m, p) => (isDetail(m, p) ? err(404, "B2B_NOT_FOUND") : undefined));
    openDetail();
    expect(await screen.findByText("列表页")).toBeTruthy();
    cleanup();
    stub(SALES, (m, p) => (isDetail(m, p) ? err(500, "COMMON_INTERNAL") : undefined));
    openDetail();
    expect(await screen.findByText("加载失败")).toBeTruthy();
  });

  it("改公司：整份保存、带版本与幂等键；冲突保留输入，刷新后按新版本再提交", async () => {
    let version = 2;
    const keys: (string | null)[] = [];
    stub(SALES, (m, p, body, headers) => {
      if (isDetail(m, p)) return { body: detail({ version }) };
      if (m === "PUT" && p === `${B}/companies/${ID}`) {
        keys.push(headers.get("Idempotency-Key"));
        return (body as { version: number }).version === version ? { body: { companyId: ID, changed: ["name"] } } : err(409, "B2B_CONFLICT");
      }
      return undefined;
    });
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "改公司资料" }));
    const dialog = await lastDialog();
    type(dialog, "公司名", " Acme Holdings ");
    type(dialog, "网站", "");
    version = 5;
    ok(dialog, /保\s*存/);
    expect(await within(dialog).findByText("内容已被他人修改，刷新后重试")).toBeTruthy();
    ok(dialog, /刷\s*新/);
    await waitFor(() => expect((within(dialog).getByRole("button", { name: /保\s*存/ }) as HTMLButtonElement).disabled).toBe(false));
    expect((within(dialog).getByLabelText("公司名") as HTMLInputElement).value).toBe(" Acme Holdings ");
    ok(dialog, /保\s*存/);
    await waitFor(() => expect(sent("PUT", `${B}/companies/${ID}`)).toHaveLength(2));
    expect(sent("PUT", `${B}/companies/${ID}`)[1].body).toEqual({ version: 5, name: "Acme Holdings", market: "US", scaleNote: "20 stores" });
    expect(keys.every((k) => !!k)).toBe(true);
    expect(new Set(keys).size).toBe(2);
  });

  it("同名公司已存在：显示后端文案，输入还在", async () => {
    stub(SALES, (m, p) => (isDetail(m, p) ? { body: detail() } : m === "PUT" ? err(409, "B2B_COMPANY_EXISTS", "已有同名、同邮箱域名的另一家公司") : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "改公司资料" }));
    const dialog = await lastDialog();
    type(dialog, "公司名", "Other Co");
    ok(dialog, /保\s*存/);
    expect(await within(dialog).findByText("已有同名、同邮箱域名的另一家公司")).toBeTruthy();
    expect((within(dialog).getByLabelText("公司名") as HTMLInputElement).value).toBe("Other Co");
  });

  it("更正联系人：不填的不发；清电话发空串", async () => {
    stub(SALES, (m, p) => (isDetail(m, p) ? { body: detail() } : m === "PUT" ? { body: { contactId: "61", changed: ["name"] } } : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "更正联系人 J***" }));
    const dialog = await lastDialog();
    expect((within(dialog).getByRole("button", { name: /保\s*存/ }) as HTMLButtonElement).disabled).toBe(true);
    type(dialog, "姓名", "Jane");
    expect((within(dialog).getByRole("button", { name: /保\s*存/ }) as HTMLButtonElement).disabled).toBe(true);
    type(dialog, "更正理由", "客户来电");
    ok(dialog, /保\s*存/);
    await waitFor(() => expect(sent("PUT", `${B}/contacts/61`)).toHaveLength(1));
    expect(sent("PUT", `${B}/contacts/61`)[0].body).toEqual({ version: 3, name: "Jane", reason: "客户来电" });
    cleanup();
    calls.length = 0;
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "更正联系人 J***" }));
    const again = await lastDialog();
    fireEvent.click(within(again).getByLabelText("清掉电话"));
    type(again, "更正理由", "客户要求");
    ok(again, /保\s*存/);
    await waitFor(() => expect(sent("PUT", `${B}/contacts/61`)).toHaveLength(1));
    expect(sent("PUT", `${B}/contacts/61`)[0].body).toEqual({ version: 3, phone: "", reason: "客户要求" });
  });

  it("没有 b2b:contact：只能改语言，不用理由", async () => {
    stub(["b2b:opportunity"], (m, p) => (isDetail(m, p) ? { body: detail() } : m === "PUT" ? { body: { contactId: "61", changed: ["language"] } } : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "更正联系人 J***" }));
    const dialog = await lastDialog();
    expect(within(dialog).queryByLabelText("姓名")).toBeNull();
    await pick("语言", "中文", dialog);
    ok(dialog, /保\s*存/);
    await waitFor(() => expect(sent("PUT", `${B}/contacts/61`)).toHaveLength(1));
    expect(sent("PUT", `${B}/contacts/61`)[0].body).toEqual({ version: 3, language: "zh" });
  });

  it("处理差异按询盘所在商机的归属显示，不看联系人能不能改", async () => {
    stub(SALES, (m, p) => (isDetail(m, p) ? { body: detail({ inquiries: [inquiry({ adoptable: false }), inquiry({ inquiryNo: "IQ-0002" })] }) } : undefined));
    openDetail();
    await screen.findByRole("button", { name: "处理差异 IQ-0002" });
    expect(screen.queryByRole("button", { name: "处理差异 IQ-0001" })).toBeNull();
  });

  it("撤销邮箱更正：只有主管、在期限内才有；理由必填", async () => {
    stub(LEAD, (m, p) => (isDetail(m, p) ? { body: detail({ contacts: [contact({ emailRevertableUntil: "2026-12-01T00:00:00Z" })] }) } : m === "POST" && p.endsWith("/email/revert") ? { body: { contactId: "61", changed: ["email"] } } : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "撤销邮箱更正 J***" }));
    const dialog = await lastDialog();
    expect((within(dialog).getByRole("button", { name: "确认撤销" }) as HTMLButtonElement).disabled).toBe(true);
    type(dialog, "撤销理由", "改错人了");
    ok(dialog, /确认撤销/);
    await waitFor(() => expect(sent("POST", `${B}/contacts/61/email/revert`)).toHaveLength(1));
    expect(sent("POST", `${B}/contacts/61/email/revert`)[0].body).toEqual({ version: 3, reason: "改错人了" });
    cleanup();
    stub(LEAD, (m, p) => (isDetail(m, p) ? { body: detail() } : undefined));
    openDetail();
    await screen.findByRole("button", { name: "更正邮箱 J***" });
    expect(screen.queryByRole("button", { name: /撤销邮箱更正/ })).toBeNull();
  });

  it("页面隐藏满 10 分钟：更正邮箱里的明文收起", async () => {
    stub(LEAD, (m, p) => (isDetail(m, p) ? { body: detail() } : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "更正邮箱 J***" }));
    const dialog = await lastDialog();
    type(dialog, "新邮箱", "new@acme.test");
    let hidden = true;
    vi.spyOn(document, "hidden", "get").mockImplementation(() => hidden);
    const now = vi.spyOn(Date, "now");
    const start = Date.now();
    now.mockReturnValue(start);
    fireEvent(document, new Event("visibilitychange"));
    hidden = false;
    now.mockReturnValue(start + 10 * 60_000);
    fireEvent(document, new Event("visibilitychange"));
    await waitFor(() => expect(screen.queryByLabelText("新邮箱")).toBeNull());
  });

  it("主管更正邮箱：理由必填，已被占用显示后端文案", async () => {
    stub(LEAD, (m, p) => (isDetail(m, p) ? { body: detail() } : m === "POST" && p.endsWith("/email") ? err(409, "B2B_EMAIL_TAKEN", "这个邮箱已是另一位联系人的") : undefined));
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "更正邮箱 J***" }));
    const dialog = await lastDialog();
    type(dialog, "新邮箱", "new@acme.test");
    const submit = () => within(dialog).getByRole("button", { name: "确认更正" }) as HTMLButtonElement;
    expect(submit().disabled).toBe(true);
    type(dialog, "更正理由", "客户来信要求");
    fireEvent.click(submit());
    expect(await within(dialog).findByText("这个邮箱已是另一位联系人的")).toBeTruthy();
    expect(sent("POST", `${B}/contacts/61/email`)[0].body).toEqual({ version: 3, email: "new@acme.test", reason: "客户来信要求" });
  });

  it("处理差异：先填理由看明文，再勾选采纳；邮箱转更正邮箱并带入", async () => {
    stub(LEAD, (m, p) =>
      isDetail(m, p)
        ? { body: detail() }
        : m === "POST" && p === `${B}/opportunities/OP-8K2F0001/contact/reveal`
          ? { body: { contactId: "61", name: "Jane", email: "jane@acme.test", phone: "+1 1", company: "Acme Gifts", diffs: { "IQ-0001": { phone: "+1 2", email: "jane2@acme.test" }, "IQ-0002": { contactName: "Zoe" } } } }
          : m === "POST" && p.endsWith("/adopt-diff")
            ? { body: { contactId: "61", changed: ["phone"] } }
            : undefined,
    );
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "处理差异 IQ-0001" }));
    let dialog = await lastDialog();
    expect(within(dialog).queryByText(/\+1 2/)).toBeNull();
    type(dialog, "查看理由", "核对电话");
    ok(dialog, /查看填写内容/);
    const phone = await screen.findByLabelText("电话：+1 1 → +1 2");
    // 别的询盘的不出现
    expect(screen.queryByText(/Zoe/)).toBeNull();
    dialog = phone.closest('[role="dialog"]') as HTMLElement;
    expect((within(dialog).getByRole("button", { name: "采纳所选" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(phone);
    ok(dialog, /采纳所选/);
    await waitFor(() => expect(sent("POST", `${B}/contacts/61/adopt-diff`)).toHaveLength(1));
    expect(sent("POST", `${B}/contacts/61/adopt-diff`)[0].body).toEqual({ version: 3, inquiryNo: "IQ-0001", fields: ["phone"], reason: "核对电话" });
    cleanup();
    openDetail();
    fireEvent.click(await screen.findByRole("button", { name: "处理差异 IQ-0001" }));
    dialog = await lastDialog();
    type(dialog, "查看理由", "核对邮箱");
    ok(dialog, /查看填写内容/);
    const line = await screen.findByText("邮箱：jane@acme.test → jane2@acme.test");
    fireEvent.click(within(line.closest('[role="dialog"]') as HTMLElement).getByRole("button", { name: "更正邮箱" }));
    expect(((await screen.findByLabelText("新邮箱")) as HTMLInputElement).value).toBe("jane2@acme.test");
  });
});

describe("商机详情里的采购商", () => {
  const opportunity = {
    opportunityNo: "OP-8K2F0001",
    version: 1,
    status: "FOLLOWING",
    queue: "SALES",
    type: "WHOLESALE",
    source: "FORM",
    companyId: ID,
    company: "Acme Gifts",
    market: "US",
    owner: { id: "2", name: "Stella" },
    actions: ["NOTE"],
    targets: [],
    contacts: [{ ...contact(), primary: true }],
    inquiries: [{ ...inquiry(), items: [], attachments: [] }],
    timeline: [{ id: "1", type: "CONTACT", actorType: "STAFF", actor: { id: "2", name: "Stella" }, meta: { action: "ADOPT", fields: "contactName,phone" }, createdAt: "2026-11-24T10:05:00Z" }],
    quotes: [],
    duplicates: [],
  };
  const open = (permissions: string[], over: Record<string, unknown> = {}) => {
    stub(permissions, (m, p) => (m === "GET" && p === `${B}/opportunities/OP-8K2F0001` ? { body: { ...opportunity, ...over } } : undefined));
    renderPage(<OpportunityDetail no="OP-8K2F0001" />, "/b2b/opportunities/OP-8K2F0001", { "/b2b/opportunities": "列表页" });
  };

  it("公司名链到采购商；自己负责的可以处理差异；时间线显示改了哪些项", async () => {
    open(SALES);
    expect((await screen.findByRole("link", { name: "Acme Gifts" })).getAttribute("href")).toBe(`/b2b/companies/${ID}`);
    expect(await screen.findByRole("button", { name: "处理差异 IQ-0001" })).toBeTruthy();
    expect(screen.getByText("采纳询盘里填写的内容：联系人、电话")).toBeTruthy();
  });

  it("未分派的、没有 b2b:contact 的没有处理差异", async () => {
    open(SALES, { owner: null });
    await screen.findByRole("link", { name: "Acme Gifts" });
    await waitFor(() => expect(calls.some((c) => c.path === "/api/admin/v1/session")).toBe(true));
    expect(screen.queryByRole("button", { name: /处理差异/ })).toBeNull();
    cleanup();
    open(["b2b:opportunity"]);
    await screen.findByRole("link", { name: "Acme Gifts" });
    expect(screen.queryByRole("button", { name: /处理差异/ })).toBeNull();
  });
});
