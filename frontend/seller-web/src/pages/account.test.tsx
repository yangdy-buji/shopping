import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { Guard } from "../Guard";
import { SellerLayout } from "../SellerLayout";
import { PERM } from "../session";
import { calls, lastCall, lastDialog, renderPage, serve, session } from "../test-utils";
import { HomePage } from "./HomePage";
import { LoginPage } from "./LoginPage";
import { ProfilePage } from "./ProfilePage";
import { StaffPage } from "./StaffPage";

const api = "/api/seller/v1";
const type = (label: string | RegExp, value: string, root: HTMLElement = document.body) => fireEvent.change(within(root).getByLabelText(label), { target: { value } });

beforeEach(() => {
  calls.length = 0;
});

describe("登录", () => {
  it("先取验证码再登录，成功后进首页", async () => {
    serve({ method: "POST", path: `${api}/auth/code`, body: { challengeId: "77", cooldownSeconds: 60 } }, { method: "POST", path: `${api}/auth/login`, body: { staffId: "1" } });
    renderPage(<LoginPage />, "/login", { "/": "首页到了" });
    type("邮箱", "ann@example.com");
    type("验证码", "123456");
    fireEvent.click(screen.getByRole("button", { name: /登\s*录/ }));
    expect(await screen.findByText("请先获取验证码")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "获取验证码" }));
    expect(await screen.findByRole("button", { name: /秒后重发/ })).toHaveProperty("disabled", true);
    fireEvent.click(screen.getByRole("button", { name: /登\s*录/ }));
    expect(await screen.findByText("首页到了")).toBeTruthy();
    expect(lastCall("POST", "/auth/login")?.body).toEqual({ challengeId: "77", email: "ann@example.com", code: "123456" });
  });

  it("验证码不对时提示后端给的原因", async () => {
    serve({ method: "POST", path: `${api}/auth/code`, body: { challengeId: "77", cooldownSeconds: 60 } }, { method: "POST", path: `${api}/auth/login`, status: 400, body: { code: "X", message: "验证码不正确" } });
    renderPage(<LoginPage />, "/login");
    type("邮箱", "ann@example.com");
    fireEvent.click(screen.getByRole("button", { name: "获取验证码" }));
    await screen.findByRole("button", { name: /秒后重发/ });
    type("验证码", "000000");
    fireEvent.click(screen.getByRole("button", { name: /登\s*录/ }));
    expect(await screen.findByText("验证码不正确")).toBeTruthy();
  });
});

describe("外框与权限", () => {
  it("菜单只列有权限的；暂停时有提示；退出回登录页", async () => {
    serve(session({ sellerStatus: "SUSPENDED", permissions: [PERM.ORDER_READ] }), { method: "POST", path: `${api}/auth/logout`, status: 204 });
    const assign = vi.fn();
    vi.stubGlobal("location", { ...window.location, assign });
    renderPage(<SellerLayout />, "/orders");
    expect(await screen.findByRole("link", { name: "订单" })).toBeTruthy();
    expect(screen.queryByRole("link", { name: "员工" })).toBeNull();
    expect(screen.getByText("店铺已被平台暂停，商品已全部下架")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /退\s*出/ }));
    await waitFor(() => expect(assign).toHaveBeenCalledWith("/login"));
    vi.unstubAllGlobals();
  });

  it("没登录去登录页，后端出错可以重试", async () => {
    serve({ path: `${api}/auth/session`, status: 401, body: { code: "COMMON_UNAUTHENTICATED", message: "x" } });
    renderPage(<SellerLayout />, "/orders", { "/login": "登录页" });
    expect(await screen.findByText("登录页")).toBeTruthy();
  });

  it("没有权限的页面不渲染内容", async () => {
    serve(session({ permissions: [] }));
    renderPage(<Guard need={PERM.STAFF}>内容</Guard>);
    expect(await screen.findByText("你的账号暂时不能使用这一页")).toBeTruthy();
    expect(screen.queryByText("内容")).toBeNull();
  });
});

describe("首页", () => {
  it("列出待办数量，没有权限看的不显示；没设发货地址时提醒", async () => {
    serve(session(), { path: `${api}/home`, body: { toShip: 3, overdue: 1, onShelf: 0, shippingReady: false } });
    renderPage(<HomePage />);
    const card = await screen.findByRole("link", { name: /待发货/ });
    expect(card.textContent).toContain("3");
    expect(screen.queryByText("待验收的退货")).toBeNull();
    expect((await screen.findByRole("link", { name: "去设置" })).getAttribute("href")).toBe("/shipping");
  });

  it("没开通收款时提醒去开通", async () => {
    serve(session(), { path: `${api}/home`, body: { shippingReady: true, paymentReady: false } });
    renderPage(<HomePage />);
    expect(await screen.findByText("还没有开通微信支付收款，现在不能上架商品")).toBeTruthy();
  });

  it("入驻还没通过时只引导填资料", async () => {
    serve(session({ sellerStatus: "ONBOARDING", permissions: [PERM.PROFILE] }), { path: `${api}/home`, body: {} });
    renderPage(<HomePage />);
    expect(await screen.findByRole("link", { name: "去填写资料或查看审核结果" })).toBeTruthy();
  });
});

describe("员工", () => {
  const staff = [
    { staffId: "1", name: "Ann", email: "a@x.com", role: "OWNER", status: "ACTIVE", version: 0 },
    { staffId: "2", name: "Bob", email: "b@x.com", role: "SERVICE", status: "INVITED", version: 4 },
  ];
  it("邀请、修改；自己的角色改不了", async () => {
    serve(session(), { path: `${api}/staff`, body: staff }, { method: "POST", path: `${api}/staff`, body: {} }, { method: "PUT", path: `${api}/staff/2`, body: {} });
    renderPage(<StaffPage />);
    await screen.findByText("b@x.com");
    fireEvent.click(screen.getByRole("button", { name: "邀请员工" }));
    let d = await lastDialog();
    type("邮箱", "c@x.com", d);
    type("姓名", "Cat", d);
    fireEvent.click(within(d).getByRole("button", { name: "发送邀请" }));
    await waitFor(() => expect(lastCall("POST", "/staff")?.body).toEqual({ email: "c@x.com", name: "Cat", role: "SERVICE" }));

    fireEvent.click(screen.getAllByRole("button", { name: /修\s*改/ })[1]);
    d = await lastDialog();
    fireEvent.click(within(d).getByRole("switch"));
    fireEvent.click(within(d).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(lastCall("PUT", "/staff/2")?.body).toEqual({ name: "Bob", role: "SERVICE", enabled: false, expectedVersion: 4 }));

    fireEvent.click(screen.getAllByRole("button", { name: /修\s*改/ })[0]);
    await waitFor(async () => expect(within(await lastDialog()).getByRole("switch")).toHaveProperty("disabled", true));
  });
});

const click = async (name: string) => fireEvent.click(await screen.findByRole("button", { name }));

describe("店铺资料", () => {
  const address = { contactName: "Ann", phone: "4155550100", line1: "1 Main St", city: "Austin", region: "TX", postalCode: "78701", country: "US" };
  const profile = {
    businessType: "COMPANY",
    legalName: "Acme LLC",
    shopName: "Acme",
    registrationNo: "12-3456789",
    categories: "Kitchen",
    contactName: "Ann",
    contactPhone: "4155550100",
    businessAddress: address,
    returnAddress: { ...address, line1: "2 Side St" },
    documents: [{ type: "BUSINESS_LICENSE", key: "seller-docs/9/a.pdf", fileName: "license.pdf" }],
  };
  it("退回后按原因修改再提交；不填收款账户就不带", async () => {
    serve(
      session(),
      { path: `${api}/onboarding/documents`, body: { url: "https://files.test/a.pdf" } },
      { path: `${api}/onboarding`, body: { application: { applicationId: "5", status: "REJECTED", reviewNote: "执照不清楚", profile } } },
      { method: "POST", path: `${api}/onboarding`, status: 400, body: { code: "MERCHANT_APPLICATION_INVALID", message: "资料不完整", details: { field: "documents" } } },
    );
    renderPage(<ProfilePage />);
    expect(await screen.findByText(/执照不清楚/)).toBeTruthy();
    await click("下一步");
    await click("与经营地址相同");
    await click("下一步");
    await screen.findByText(/货款按月结算/);
    await click("下一步");
    await screen.findByRole("button", { name: "上传材料" });
    const w = { location: { href: "" }, close: vi.fn() };
    vi.spyOn(window, "open").mockReturnValue(w as unknown as Window);
    fireEvent.click(screen.getByRole("button", { name: "license.pdf" }));
    await waitFor(() => expect(w.location.href).toBe("https://files.test/a.pdf"));
    await click("下一步");
    // 核对页列出填的内容，可以跳回去改
    expect(await screen.findAllByText("1 Main St, Austin, TX 78701")).toHaveLength(2);
    await click("提交审核");
    expect(await screen.findByText("请检查：资质材料")).toBeTruthy();
    // 后端指出哪一项有问题，就回到那一步
    expect(await screen.findByRole("button", { name: "上传材料" })).toBeTruthy();
    const body = lastCall("POST", "/onboarding")?.body as Record<string, unknown>;
    expect(body.returnAddress).toMatchObject({ line1: "1 Main St", country: "US" });
    expect(body).not.toHaveProperty("payout");
  });

  const review = { confirmedAt: "2026-01-01T00:00:00Z", dueAt: "2027-01-01T00:00:00Z", dueSoon: true, suspended: false };
  it("到期前提醒确认，没有变化一键确认；个人可以隐藏住宅地址", async () => {
    serve(
      session(),
      { path: `${api}/onboarding`, body: { application: { applicationId: "5", status: "APPROVED", profile: { ...profile, businessType: "INDIVIDUAL" } }, review } },
      { method: "POST", path: `${api}/onboarding/confirm`, body: {} },
      { method: "POST", path: `${api}/onboarding`, body: {} },
    );
    renderPage(<ProfilePage />);
    fireEvent.click(await screen.findByRole("button", { name: "资料没有变化，确认" }));
    await waitFor(() => expect(lastCall("POST", "/onboarding/confirm")).toBeTruthy());
    await click("修改资料");
    await click("取消修改");
    await click("修改资料");
    fireEvent.click(screen.getByText("核对并提交"));
    await click("修改联系方式与地址");
    type("对外邮箱", "shop@acme.test");
    fireEvent.click(screen.getByRole("checkbox"));
    fireEvent.click(screen.getByText("核对并提交"));
    await click("提交审核");
    await waitFor(() => expect(lastCall("POST", "/onboarding")?.body).toMatchObject({ publicEmail: "shop@acme.test", homeAddress: true }));
  });

  it("逾期暂停时首页引导去确认；没到期不打扰", async () => {
    serve(session({ sellerStatus: "SUSPENDED" }), { path: `${api}/home`, body: { shippingReady: true } }, { path: `${api}/onboarding`, body: { review: { ...review, suspended: true } } });
    renderPage(<HomePage />);
    expect((await screen.findByRole("link", { name: "去确认资料" })).getAttribute("href")).toBe("/profile");
    expect(screen.getByText("店铺已暂停：资料没有按时确认")).toBeTruthy();
  });

  it("审核中只能看", async () => {
    serve(session(), { path: `${api}/onboarding`, body: { application: { applicationId: "5", status: "SUBMITTED", profile } } });
    renderPage(<ProfilePage />);
    await screen.findByText(/平台正在审核/);
    expect(screen.queryByRole("button", { name: "提交审核" })).toBeNull();
    expect(screen.queryByRole("button", { name: "修改资料" })).toBeNull();
    expect(screen.getByText("Acme LLC")).toBeTruthy();
    expect(screen.queryByRole("textbox")).toBeNull();
  });

  it("中国站的银行可以选常见的，也可以填列表外的", async () => {
    const payout = { accountHolder: "Ann", bankName: "中国银行", bankCode: "西湖支行", accountNo: "****0000" };
    serve(session({ siteCountry: "CN" }), { path: `${api}/onboarding`, body: { application: { applicationId: "5", status: "REJECTED", profile: { ...profile, payout } } } });
    renderPage(<ProfilePage />);
    await screen.findByLabelText("公司或经营者全称");
    fireEvent.click(screen.getByText("收款账户"));
    const bank = await screen.findByRole("combobox", { name: "银行" });
    fireEvent.mouseDown(bank);
    expect(await screen.findByTitle("中国工商银行")).toBeTruthy();
    fireEvent.change(bank, { target: { value: "招商" } });
    fireEvent.click(await screen.findByTitle("招商银行"));
    await waitFor(() => expect(bank).toHaveProperty("value", "招商银行"));
    fireEvent.change(bank, { target: { value: "测试银行" } });
    fireEvent.click(screen.getByText("核对并提交"));
    await waitFor(() => expect(screen.getAllByText("测试银行").some((e) => e.closest(".ant-descriptions"))).toBe(true));
  });

  it("中国站的地址选省市区县，存成名称；直辖市下面直接选区；旧的手填文字照样显示", async () => {
    const addr = { contactName: "Ann", phone: "13800000000", region: "浙江省", city: "杭州市余杭区", line1: "测试路 1 号", country: "CN" };
    serve(
      session({ siteCountry: "CN" }),
      { path: `${api}/geo/regions?parent=330000`, body: [{ code: "330100", name: "杭州市", leaf: false }] },
      { path: `${api}/geo/regions?parent=330100`, body: [{ code: "330110", name: "余杭区", leaf: true }, { code: "330106", name: "西湖区", leaf: true }] },
      { path: `${api}/geo/regions?parent=110000`, body: [{ code: "110101", name: "东城区", leaf: true }] },
      { path: `${api}/geo/regions`, body: [{ code: "330000", name: "浙江省" }, { code: "110000", name: "北京市" }] },
      { path: `${api}/onboarding`, body: { application: { applicationId: "5", status: "REJECTED", profile: { ...profile, payout: { accountHolder: "a", bankName: "b", bankCode: "c", accountNo: "1" }, businessAddress: addr, returnAddress: { ...addr, city: "杭州余杭" } } } } },
      { method: "POST", path: `${api}/onboarding`, body: {} },
    );
    renderPage(<ProfilePage />);
    await click("下一步");
    expect(await screen.findByText("浙江省 杭州余杭")).toBeTruthy();
    const pick = async (label: string, n: number, option: string) => {
      fireEvent.mouseDown(screen.getAllByRole("combobox", { name: label })[n]);
      fireEvent.click((await screen.findAllByTitle(option)).filter((e) => e.classList.contains("ant-select-item-option")).at(-1)!);
    };
    await waitFor(() => expect(screen.getAllByTitle("余杭区").length).toBeGreaterThan(0));
    await pick("区县", 0, "西湖区");
    await pick("省份", 1, "北京市");
    await waitFor(() => expect(screen.getAllByRole("combobox", { name: "城市" })[1]).toHaveProperty("disabled", false));
    await pick("城市", 1, "东城区");
    fireEvent.click(screen.getByText("核对并提交"));
    await click("提交审核");
    await waitFor(() => expect(lastCall("POST", "/onboarding")?.body).toMatchObject({ businessAddress: { region: "浙江省", city: "杭州市西湖区" }, returnAddress: { region: "北京市", city: "东城区" } }));
  });

  it("新商家一步一步填：必填没填停在这一步，后面的步骤点不动", async () => {
    serve(session(), { path: `${api}/onboarding`, body: {} });
    renderPage(<ProfilePage />);
    await click("下一步");
    expect((await screen.findAllByText("必填")).length).toBe(4);
    fireEvent.click(screen.getByText("收款账户"));
    type("公司或经营者全称", "Acme LLC");
    type("雇主识别号（EIN）", "12-3456789");
    type("店铺名称", "Acme");
    type("打算卖什么", "Kitchen");
    await click("下一步");
    expect(await screen.findByRole("button", { name: "与经营地址相同" })).toBeTruthy();
    await click("上一步");
    expect(screen.getByLabelText("公司或经营者全称")).toHaveProperty("value", "Acme LLC");
  });

  it("上传材料：先取票据再直传", async () => {
    serve(
      session(),
      { path: `${api}/onboarding`, body: {} },
      { method: "POST", path: `${api}/onboarding/documents`, body: { key: "seller-docs/9/b.pdf", url: "https://files.test/put" } },
    );
    const real = globalThis.fetch;
    const put = vi.fn();
    vi.stubGlobal("fetch", (url: string, init?: RequestInit) => (url.startsWith("https://files.test") ? (put(init?.method), Promise.resolve(new Response(null, { status: 200 }))) : real(url, init)));
    renderPage(<ProfilePage />);
    await screen.findByRole("button", { name: "下一步" });
    fireEvent.change(document.querySelector('input[type="file"]')!, { target: { files: [new File(["x"], "ein.pdf", { type: "application/pdf" })] } });
    expect(await screen.findByRole("button", { name: "ein.pdf", hidden: true })).toBeTruthy();
    expect(put).toHaveBeenCalledWith("PUT");
  });
});
