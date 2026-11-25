import { act, cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, pick, renderPage, serve, type Route_ } from "../../test-utils";
import { ChatDeskPage } from "./ChatDeskPage";
import { ChatPresenceControl } from "./ChatPresenceControl";
import { ChatSettingsPage } from "./ChatSettingsPage";
import { unreadCount, type ChatMessage, type ChatSession } from "./chatApi";

const BASE = "/api/admin/v1/chat";
const AGENT = ["chat:agent"];
const staff = (permissions: string[]): Route_ => ({ path: "/api/admin/v1/session", body: { staffId: "2", displayName: "Li Lei", permissions } });
const presence = (status = "ONLINE", enabled = true): Route_ => ({
  method: "POST",
  path: `${BASE}/presence/heartbeat`,
  body: { enabled, status, serving: 1, capacity: 5 },
});

const session = (over: Partial<ChatSession> = {}): ChatSession => ({
  id: "900719925474099301",
  sessionNo: "CS-1",
  status: "WAITING_HUMAN",
  language: "en",
  page: "/products/enamel-pins",
  listingSlug: "enamel-pins",
  listSlugs: ["enamel-pins", "lapel-pins"],
  signedIn: true,
  contactSubmitted: false,
  needsFollowup: false,
  buyerOnline: true,
  lastSeq: 1,
  version: 1,
  lastActivityAt: "2026-11-24T10:00:00Z",
  createdAt: "2026-11-24T10:00:00Z",
  actions: ["ACCEPT", "TAKE_OVER"],
  ...over,
});
const MINE = session({ status: "HUMAN_ACTIVE", agentId: "2", agentName: "Li Lei", version: 2, actions: ["SEND", "TRANSFER", "END"] });
const buyerSays: ChatMessage = { seq: 1, sender: "BUYER", text: "What is the MOQ?", language: "en", translations: {}, createdAt: "2026-11-24T10:00:00Z" };
const queue = (...items: ChatSession[]) => ({ items, total: items.length });
const desk = (over: Record<string, unknown> = {}): Route_ => ({
  path: `${BASE}/desk`,
  body: { enabled: true, waiting: queue(), mine: queue(), followup: queue(), ai: queue(), message: queue(), ...over },
});
const ID = session().id!;
const ONE = `${BASE}/sessions/${ID}`;
const transcript = (s: ChatSession, items: ChatMessage[] = [buyerSays]): Route_ => ({ path: `${ONE}/transcript`, body: { items, session: s } });
const detail = (s: ChatSession, over: Record<string, unknown> = {}): Route_ => ({
  path: ONE,
  body: {
    session: s,
    contact: { name: "J*** B***", email: "j***@acme.example", verified: true },
    listings: [
      { slug: "enamel-pins", refNo: "VS-0001", titleZh: "珐琅徽章", titleEn: "Enamel pins" },
      { slug: "lapel-pins", refNo: null, titleZh: null, titleEn: null },
    ],
    events: [{ type: "STATUS", from: "NEW", to: "WAITING_HUMAN", reason: "BUYER_MESSAGE", actor: "BUYER", at: "2026-11-24T10:00:00Z" }],
    ...over,
  },
});
const sent = (method: string, path: string) => calls.filter((c) => c.method === method && c.path === path);

beforeEach(() => {
  calls.length = 0;
  document.title = "VS Mall";
  document.cookie = "XSRF-TOKEN=t";
});
afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe("在线接待：队列与会话", () => {
  it("排队里打开会话：原文、掩码联系人、商品与清单、处理记录；接起后可以回复", async () => {
    const waiting = session();
    serve(staff(AGENT), presence(), desk({ waiting: queue(waiting) }), { method: "POST", path: `${ONE}/accept`, body: MINE }, transcript(waiting), detail(waiting));
    renderPage(<ChatDeskPage />, "/chat/desk");
    fireEvent.click(await screen.findByRole("button", { name: /CS-1/ }));
    expect(await screen.findByText("What is the MOQ?")).toBeTruthy();
    expect(await screen.findByText(/j\*\*\*@acme\.example/)).toBeTruthy();
    expect(screen.getAllByText("VS-0001 珐琅徽章").length).toBe(2);
    expect(screen.getByText("lapel-pins")).toBeTruthy();
    expect(screen.getByText(/状态变更 → 等待接起 · 买家发消息/)).toBeTruthy();
    expect(screen.queryByLabelText("回复")).toBeNull();
    expect(screen.getByText("只读：接起或接管后才能回复")).toBeTruthy();

    await waitFor(() => expect((screen.getByRole("button", { name: /^接\s?起$/ }) as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(screen.getByRole("button", { name: /^接\s?起$/ }));
    expect(await screen.findByLabelText("回复")).toBeTruthy();
    expect(sent("POST", `${ONE}/accept`)).toHaveLength(1);
  });

  it("离线时不能接起、接管，并提示先上线", async () => {
    const waiting = session();
    serve(staff(AGENT), presence("OFFLINE"), desk({ waiting: queue(waiting) }), transcript(waiting), detail(waiting));
    renderPage(<ChatDeskPage />, `/chat/desk?session=${ID}`);
    expect(await screen.findByText(/你现在是离线/)).toBeTruthy();
    expect(((await screen.findByRole("button", { name: /^接\s?起$/ })) as HTMLButtonElement).disabled).toBe(true);
    expect((screen.getByRole("button", { name: /^接\s?管$/ }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("只有 chat:manage：能看，没有动作，也不发心跳", async () => {
    const plain = session({ actions: [] });
    serve(staff(["chat:manage"]), desk({ waiting: queue(plain) }), transcript(plain), detail(plain));
    renderPage(<ChatDeskPage />, `/chat/desk?session=${ID}`);
    expect(await screen.findByText("What is the MOQ?")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /^接\s?起$/ })).toBeNull();
    expect(sent("POST", `${BASE}/presence/heartbeat`)).toHaveLength(0);
  });

  it("?session= 不在任何队列里也能打开；看不到时给原因和重试", async () => {
    const routes = [staff(AGENT), presence(), desk()];
    serve(...routes, { path: `${ONE}/transcript`, status: 404, body: { code: "CHAT_NOT_FOUND", message: "未找到该会话。" } });
    renderPage(<ChatDeskPage />, `/chat/desk?session=${ID}`);
    expect(await screen.findByText("未找到该会话。")).toBeTruthy();
    const closed = session({ status: "CLOSED", actions: [] });
    serve(...routes, transcript(closed), detail(closed));
    fireEvent.click(screen.getByRole("button", { name: /^重\s?试$/ }));
    expect(await screen.findByText("What is the MOQ?")).toBeTruthy();
    expect(screen.getByText("会话已结束")).toBeTruthy();
  });

  it("开关关着：说明只能看，动作不可用", async () => {
    const waiting = session();
    serve(staff(AGENT), presence("ONLINE", false), desk({ enabled: false, waiting: queue(waiting) }), transcript(waiting), detail(waiting));
    renderPage(<ChatDeskPage />, `/chat/desk?session=${ID}`);
    expect(await screen.findByText(/在线聊天开关没有打开/)).toBeTruthy();
    expect(((await screen.findByRole("button", { name: /^接\s?起$/ })) as HTMLButtonElement).disabled).toBe(true);
  });

  it("商机号链到商机详情（有权限时），没有权限只显示号", async () => {
    const s = session({ opportunityNo: "OP-9" });
    serve(staff(["chat:agent", "b2b:opportunity"]), presence(), desk(), transcript(s), detail(s));
    renderPage(<ChatDeskPage />, `/chat/desk?session=${ID}`);
    const link = await screen.findByRole("link", { name: "OP-9" });
    expect(link.getAttribute("href")).toBe("/b2b/opportunities/OP-9");
    cleanup();
    serve(staff(AGENT), presence(), desk(), transcript(s), detail(s));
    renderPage(<ChatDeskPage />, `/chat/desk?session=${ID}`);
    expect(await screen.findByText("OP-9")).toBeTruthy();
    expect(screen.queryByRole("link", { name: "OP-9" })).toBeNull();
  });

  it("原文 / 译文切换：有中文译文显示译文，没有就显示原文并标注", async () => {
    const translated: ChatMessage = { ...buyerSays, translations: { zh: "起订量是多少？" } };
    const second: ChatMessage = { ...buyerSays, seq: 2, text: "Thanks" };
    serve(staff(AGENT), presence(), desk(), transcript(MINE, [translated, second]), detail(MINE));
    renderPage(<ChatDeskPage />, `/chat/desk?session=${ID}`);
    expect(await screen.findByText("What is the MOQ?")).toBeTruthy();
    fireEvent.click(screen.getByText("译文"));
    expect(await screen.findByText("起订量是多少？")).toBeTruthy();
    expect(screen.getByText("Thanks")).toBeTruthy();
    expect(screen.getByText(/暂无译文/)).toBeTruthy();
  });
});

describe("在线接待：回复与处理", () => {
  const own = (...extra: Route_[]) => serve(staff(AGENT), presence(), desk({ mine: queue(MINE) }), ...extra, transcript(MINE), detail(MINE));

  it("回车发送，组字与 Shift + 回车不发；失败后重发沿用同一个消息号，成功后清空", async () => {
    own({ method: "POST", path: `${ONE}/messages`, status: 502, body: {} });
    renderPage(<ChatDeskPage />, `/chat/desk?session=${ID}`);
    const box = (await screen.findByLabelText("回复")) as HTMLTextAreaElement;
    fireEvent.change(box, { target: { value: "500 pcs" } });
    fireEvent.keyDown(box, { key: "Enter", shiftKey: true });
    fireEvent.keyDown(box, { key: "Enter", isComposing: true });
    expect(sent("POST", `${ONE}/messages`)).toHaveLength(0);
    fireEvent.keyDown(box, { key: "Enter" });
    await waitFor(() => expect(sent("POST", `${ONE}/messages`)).toHaveLength(1));
    await waitFor(() => expect(screen.getByRole("button", { name: /发\s?送/ }).className).not.toContain("loading"));
    expect(box.value).toBe("500 pcs");

    const reply: ChatMessage = { seq: 2, sender: "AGENT", text: "500 pcs", language: "en", agentId: "2", agentName: "Li Lei", createdAt: "2026-11-24T10:01:00Z" };
    own({ method: "POST", path: `${ONE}/messages`, body: reply });
    fireEvent.keyDown(box, { key: "Enter" });
    expect(await within(screen.getByRole("log")).findByText("500 pcs")).toBeTruthy();
    const bodies = sent("POST", `${ONE}/messages`).map((c) => c.body as { clientMessageId: string; text: string });
    expect(bodies).toHaveLength(2);
    expect(bodies[0].clientMessageId).toBe(bodies[1].clientMessageId);
    expect(bodies[0].clientMessageId).toMatch(/^[A-Za-z0-9_-]{8,64}$/);
    await waitFor(() => expect(box.value).toBe(""));
    expect(within(screen.getByRole("log")).getByText(/^我 ·/)).toBeTruthy();
    // 下一条是新的号
    fireEvent.change(box, { target: { value: "500 pcs" } });
    fireEvent.keyDown(box, { key: "Enter" });
    await waitFor(() => expect(sent("POST", `${ONE}/messages`)).toHaveLength(3));
    expect((sent("POST", `${ONE}/messages`)[2].body as { clientMessageId: string }).clientMessageId).not.toBe(bodies[0].clientMessageId);
  });

  it("被接管后发不出去：说明没有发出，内容留着", async () => {
    own({ method: "POST", path: `${ONE}/messages`, status: 409, body: { code: "CHAT_CONFLICT", message: "会话已在别处更新，请刷新后重试。" } });
    renderPage(<ChatDeskPage />, `/chat/desk?session=${ID}`);
    const box = (await screen.findByLabelText("回复")) as HTMLTextAreaElement;
    fireEvent.change(box, { target: { value: "hello" } });
    fireEvent.click(screen.getByRole("button", { name: /发\s?送/ }));
    expect(await screen.findByText("会话已不由你接待，消息没有发出")).toBeTruthy();
    expect(box.value).toBe("hello");
  });

  it("换会话再回来，没发出的内容还在", async () => {
    const other = { ...MINE, id: "8", sessionNo: "CS-8" };
    serve(
      staff(AGENT),
      presence(),
      desk({ mine: queue(MINE, other) }),
      transcript(MINE),
      { path: `${BASE}/sessions/8/transcript`, body: { items: [], session: other } },
      { path: `${BASE}/sessions/8`, body: { session: other, listings: [], events: [] } },
      detail(MINE),
    );
    renderPage(<ChatDeskPage />, `/chat/desk?session=${ID}`);
    fireEvent.change(await screen.findByLabelText("回复"), { target: { value: "draft" } });
    fireEvent.click(await screen.findByText(/^我的（2）/));
    fireEvent.click(await screen.findByRole("button", { name: /CS-8/ }));
    expect(await screen.findByText("还没有消息")).toBeTruthy();
    expect((screen.getByLabelText("回复") as HTMLTextAreaElement).value).toBe("");
    fireEvent.click(screen.getByRole("button", { name: /CS-1/ }));
    expect(((await screen.findByLabelText("回复")) as HTMLTextAreaElement).value).toBe("draft");
  });

  it("转交：只列其他在线的坐席，满的不能选", async () => {
    own(
      {
        path: `${BASE}/agents`,
        body: [
          { agentId: "2", name: "Li Lei", status: "ONLINE", serving: 1, capacity: 5, available: true },
          { agentId: "3", name: "Han", status: "ONLINE", serving: 0, capacity: 5, available: true },
          { agentId: "4", name: "Away", status: "AWAY", serving: 0, capacity: 5, available: false },
        ],
      },
      { method: "POST", path: `${ONE}/transfer`, body: { ...MINE, agentId: "3", agentName: "Han", version: 3, actions: [] } },
    );
    renderPage(<ChatDeskPage />, `/chat/desk?session=${ID}`);
    fireEvent.click(await screen.findByRole("button", { name: /转\s?交/ }));
    const dialog = await lastDialog();
    await waitFor(() => expect(calls.some((c) => c.path === `${BASE}/agents`)).toBe(true));
    await pick("转交给", "Han（接待 0 / 5）", dialog);
    expect(screen.queryByText(/^Away（/)).toBeNull();
    expect(screen.queryByText(/^Li Lei（/)).toBeNull();
    fireEvent.click(within(dialog).getByRole("button", { name: /转\s?交/ }));
    await waitFor(() => expect(sent("POST", `${ONE}/transfer`)[0]?.body).toEqual({ agentId: "3" }));
    expect(await screen.findByText("只读：接起或接管后才能回复")).toBeTruthy();
  });

  it("结束要确认；清除待跟进", async () => {
    const s = { ...MINE, needsFollowup: true, followupReason: "MESSAGE_LEFT" as const, actions: ["SEND", "END", "CLEAR_FOLLOWUP"] as ChatSession["actions"] };
    serve(
      staff(AGENT),
      presence(),
      desk(),
      { method: "POST", path: `${ONE}/followup/clear`, body: { ...s, needsFollowup: false, version: 3, actions: ["SEND", "END"] } },
      { method: "POST", path: `${ONE}/end`, body: { ...MINE, status: "CLOSED", version: 4, actions: ["TAKE_OVER"] } },
      transcript(s),
      detail(s),
    );
    renderPage(<ChatDeskPage />, `/chat/desk?session=${ID}`);
    expect(await screen.findByText("待跟进：买家留言")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "清除待跟进" }));
    await waitFor(() => expect(screen.queryByText("待跟进：买家留言")).toBeNull());
    fireEvent.click(screen.getByRole("button", { name: "结束会话" }));
    expect(sent("POST", `${ONE}/end`)).toHaveLength(0);
    fireEvent.click(await screen.findByRole("button", { name: /确\s?定|OK/ }));
    expect(await screen.findByText("会话已结束")).toBeTruthy();
  });

  it("队列先知道变化（别人接走、买家继续）时以新版本为准", async () => {
    const stolen = { ...MINE, agentId: "3", agentName: "Han", version: 9, actions: [] };
    serve(staff(AGENT), presence(), desk({ mine: queue(stolen) }), transcript(MINE), detail(MINE));
    renderPage(<ChatDeskPage />, `/chat/desk?session=${ID}`);
    expect(await screen.findByText("只读：接起或接管后才能回复")).toBeTruthy();
    expect(screen.queryByLabelText("回复")).toBeNull();
  });
});

describe("历史会话", () => {
  it("按关键词、状态、待跟进查询；只有管理能选“只看我接待的”", async () => {
    serve(staff(["chat:manage"]), desk(), { path: `${BASE}/sessions?`, body: { items: [session({ status: "CLOSED" })], total: 1 } });
    renderPage(<ChatDeskPage />, "/chat/desk");
    fireEvent.click(await screen.findByText("历史会话"));
    expect(await screen.findByRole("button", { name: /CS-1/ })).toBeTruthy();
    fireEvent.change(screen.getByLabelText("关键词"), { target: { value: " moq " } });
    await pick("状态", "已结束");
    fireEvent.click(screen.getByLabelText("待跟进"));
    fireEvent.click(screen.getByLabelText("只看我接待的"));
    fireEvent.click(screen.getByRole("button", { name: /查\s?询/ }));
    await waitFor(() => {
      const url = new URL(calls.filter((c) => c.path.startsWith(`${BASE}/sessions?`)).at(-1)!.path, "http://x");
      expect(Object.fromEntries(url.searchParams)).toEqual({ keyword: "moq", status: "CLOSED", needsFollowup: "true", mine: "true", page: "1", size: "20" });
    });
  });

  it("没有 chat:manage 只看自己接待过的", async () => {
    serve(staff(AGENT), presence(), desk(), { path: `${BASE}/sessions?`, body: { items: [], total: 0 } });
    renderPage(<ChatDeskPage />, "/chat/desk");
    fireEvent.click(await screen.findByText("历史会话"));
    expect(await screen.findByText("只显示你接待过的会话")).toBeTruthy();
    expect(screen.queryByLabelText("只看我接待的")).toBeNull();
  });
});

describe("接待状态", () => {
  it("每 30 秒心跳（标签页在后台也跳），后台时队列降到 15 秒一次，未读数放进标题，离开时恢复", async () => {
    vi.useFakeTimers();
    vi.spyOn(document, "visibilityState", "get").mockReturnValue("hidden");
    serve(presence(), desk({ waiting: queue(session()), mine: queue({ ...MINE, unansweredSince: "2026-11-24T10:00:00Z" }, { ...MINE, id: "8" }) }));
    const { unmount } = renderPage(<ChatPresenceControl />);
    await act(() => vi.advanceTimersByTimeAsync(100));
    expect(document.title).toBe("(2) VS Mall");
    await act(() => vi.advanceTimersByTimeAsync(60_000));
    expect(sent("POST", `${BASE}/presence/heartbeat`)).toHaveLength(3);
    expect(sent("GET", `${BASE}/desk`).length).toBeGreaterThanOrEqual(4);
    expect(sent("GET", `${BASE}/desk`).length).toBeLessThanOrEqual(6);
    unmount();
    expect(document.title).toBe("VS Mall");
  });

  it("切换状态；失败说明原因", async () => {
    serve(presence("OFFLINE"), { method: "PUT", path: `${BASE}/presence`, body: { enabled: true, status: "ONLINE", serving: 0, capacity: 5 } }, desk());
    renderPage(<ChatPresenceControl />);
    expect(await screen.findByText("离线")).toBeTruthy();
    expect(sent("GET", `${BASE}/desk`)).toHaveLength(0);
    await pick("接待状态", "在线");
    await waitFor(() => expect(sent("PUT", `${BASE}/presence`)[0]?.body).toEqual({ status: "ONLINE" }));
    await waitFor(() => expect(sent("GET", `${BASE}/desk`).length).toBeGreaterThan(0));
    serve({ method: "PUT", path: `${BASE}/presence`, status: 503, body: { code: "CHAT_DISABLED", message: "在线聊天暂不可用。" } }, presence(), desk());
    await pick("接待状态", "暂离");
    expect(await screen.findByText("在线聊天暂不可用。")).toBeTruthy();
  });

  it("前台 5 秒取一次队列；别处改了标题，恢复时不改回旧的", async () => {
    vi.useFakeTimers();
    serve(presence(), desk({ waiting: queue(session()) }));
    const { unmount } = renderPage(<ChatPresenceControl />);
    await act(() => vi.advanceTimersByTimeAsync(100));
    expect(document.title).toBe("(1) VS Mall");
    await act(() => vi.advanceTimersByTimeAsync(30_000));
    expect(sent("GET", `${BASE}/desk`).length).toBeGreaterThanOrEqual(6);
    document.title = "(1) 别的标题";
    unmount();
    expect(document.title).toBe("别的标题");
  });

  it("关页面时告知后端（在线才发），请求在卸载后照发", async () => {
    serve(presence(), desk(), { method: "POST", path: `${BASE}/presence/leave`, status: 204 });
    renderPage(<ChatPresenceControl />);
    await waitFor(() => expect(sent("GET", `${BASE}/desk`).length).toBeGreaterThan(0));
    fireEvent(window, new Event("pagehide"));
    await waitFor(() => expect(sent("POST", `${BASE}/presence/leave`)).toHaveLength(1));
    const call = vi.mocked(fetch).mock.calls.find(([url]) => String(url).endsWith("/presence/leave"))!;
    expect(call[1]?.keepalive).toBe(true);
    expect(new Headers(call[1]?.headers).get("X-XSRF-TOKEN")).toBeTruthy();
    cleanup();
    fireEvent(window, new Event("pagehide"));
    expect(sent("POST", `${BASE}/presence/leave`)).toHaveLength(1);

    calls.length = 0;
    serve(presence("OFFLINE"));
    renderPage(<ChatPresenceControl />);
    expect(await screen.findByText("离线")).toBeTruthy();
    fireEvent(window, new Event("pagehide"));
    expect(sent("POST", `${BASE}/presence/leave`)).toHaveLength(0);
  });

  it("开关关着不显示", async () => {
    serve(presence("ONLINE", false));
    const { container } = renderPage(<ChatPresenceControl />);
    await waitFor(() => expect(sent("POST", `${BASE}/presence/heartbeat`)).toHaveLength(1));
    expect(container.querySelector(".ant-select")).toBeNull();
    expect(sent("GET", `${BASE}/desk`)).toHaveLength(0);
  });

  it("未读数 = 排队总数 + 我接待而没回的", () => {
    expect(unreadCount(undefined)).toBe(0);
    expect(unreadCount({ waiting: { items: [], total: 60 }, mine: { items: [{ ...MINE, unansweredSince: "x" }, MINE], total: 2 } })).toBe(61);
  });
});

describe("聊天设置", () => {
  const hours = { timezone: "Asia/Shanghai", days: [{ day: "MON", open: "09:00", close: "18:00" }], holidays: ["2027-01-01"] };
  const get = (body: unknown): Route_ => ({ path: `${BASE}/settings`, body });

  it("保存接待时间：带版本，只提交打开的日子", async () => {
    serve(staff(["chat:manage", "system:config"]), { method: "PUT", path: `${BASE}/settings`, body: { hours, version: 4 } }, get({ hours, version: 3 }));
    renderPage(<ChatSettingsPage />, "/chat/settings");
    fireEvent.click(await screen.findByLabelText("周二"));
    fireEvent.click(screen.getByRole("button", { name: /保\s?存/ }));
    await waitFor(() =>
      expect(sent("PUT", `${BASE}/settings`)[0]?.body).toEqual({
        hours: { ...hours, days: [...hours.days, { day: "TUE", open: "09:00", close: "18:00" }] },
        version: 3,
      }),
    );
    expect(await screen.findByText("已保存")).toBeTruthy();
    expect(screen.getByRole("link", { name: "参数与功能开关" }).getAttribute("href")).toBe("/system/config");
  });

  it("关掉展示提交 null；一天都没选不提交", async () => {
    serve(staff(["chat:manage"]), { method: "PUT", path: `${BASE}/settings`, body: { hours: null, version: 1 } }, get({ hours: null, version: 0 }));
    renderPage(<ChatSettingsPage />, "/chat/settings");
    const shown = await screen.findByLabelText("展示人工接待时间");
    expect(screen.queryByLabelText("周一")).toBeNull();
    fireEvent.click(shown);
    await screen.findByLabelText("周一");
    fireEvent.click(screen.getByRole("button", { name: /保\s?存/ }));
    expect(await screen.findByText("至少选一天")).toBeTruthy();
    expect(sent("PUT", `${BASE}/settings`)).toHaveLength(0);
    fireEvent.click(shown);
    fireEvent.click(screen.getByRole("button", { name: /保\s?存/ }));
    await waitFor(() => expect(sent("PUT", `${BASE}/settings`)[0]?.body).toEqual({ hours: null, version: 0 }));
  });

  it("别人先改了：提示并重新取", async () => {
    serve(staff(["chat:manage"]), { method: "PUT", path: `${BASE}/settings`, status: 409, body: { code: "CHAT_CONFLICT", message: "x" } }, get({ hours, version: 3 }));
    renderPage(<ChatSettingsPage />, "/chat/settings");
    fireEvent.click(await screen.findByRole("button", { name: /保\s?存/ }));
    expect(await screen.findByText("内容已被他人修改，刷新后重试")).toBeTruthy();
    await waitFor(() => expect(sent("GET", `${BASE}/settings`)).toHaveLength(2));
  });
});
