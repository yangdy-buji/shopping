import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve, type Route_ } from "../../test-utils";
import { SellersPage } from "./SellersPage";

const base = "/api/admin/v1/merchant/sellers";
const session = (permissions: string[]): Route_ => ({ path: "/api/admin/v1/session", body: { staffId: "5", permissions } });
const seller = { sellerId: "9", name: "Acme", cooperationMode: "CONSIGNMENT", status: "ONBOARDING", pendingApplicationId: "70" };
const address = { contactName: "Ann", phone: "1", line1: "1 Main St", city: "SF", region: "CA", postalCode: "94105", country: "US" };
const detail = {
  seller,
  applications: [
    {
      applicationId: "70",
      kind: "ONBOARDING",
      status: "SUBMITTED",
      profile: {
        businessType: "COMPANY",
        legalName: "Acme LLC",
        shopName: "Acme Shop",
        categories: "Kitchen",
        businessAddress: address,
        returnAddress: address,
        payout: { accountHolder: "Acme LLC", bankName: "Bank", bankCode: "1100", accountNo: "****6789" },
        documents: [{ type: "BUSINESS_LICENSE", key: "seller-docs/9/a.pdf", fileName: "a.pdf" }],
      },
    },
  ],
  staff: [{ staffId: "8", email: "o@example.test", name: "Ann", role: "OWNER", status: "ACTIVE" }],
};
const posts = () => calls.filter((c) => c.method === "POST");
const OK = /OK|确\s*定/;

describe("入驻商家", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("审核人能看完整账号、退回必须写原因，但不能邀请或取消邀请", async () => {
    serve(
      session(["merchant:review"]),
      { method: "POST", path: `${base}/applications/70/payout`, body: { accountHolder: "Acme LLC", bankName: "Bank", bankCode: "1100", accountNo: "123456789" } },
      { method: "POST", path: `${base}/applications/70/review`, body: detail },
      { path: `${base}/9`, body: detail },
      { path: `${base}?`, body: { items: [seller], total: 1 } },
    );
    renderPage(<SellersPage />);
    fireEvent.click(await screen.findByText("去审核"));
    expect(await screen.findByText(/\*{4}6789/)).toBeTruthy();
    expect(screen.queryByText("邀请商家")).toBeNull();
    expect(screen.queryByText("取消邀请")).toBeNull();
    fireEvent.click(screen.getByText("查看完整账号"));
    expect(await screen.findByText(/123456789/)).toBeTruthy();

    fireEvent.click(screen.getByText("退回修改"));
    const input = await screen.findByLabelText("理由");
    const dialog = input.closest('[role="dialog"]') as HTMLElement;
    const ok = within(dialog).getByRole("button", { name: OK });
    expect((ok as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(input, { target: { value: " 执照不清楚 " } });
    fireEvent.click(ok);
    await waitFor(() => expect(posts().at(-1)?.body).toEqual({ approved: false, note: "执照不清楚" }));
  });

  it("商家详情显示资料确认的到期日与逾期暂停", async () => {
    const review = { confirmedAt: "2026-01-01T00:00:00Z", dueAt: "2027-01-01T00:00:00Z", dueSoon: true, suspended: false };
    serve(session(["merchant:manage"]), { path: `${base}/9`, body: { ...detail, review } }, { path: `${base}?`, body: { items: [seller], total: 1 } });
    renderPage(<SellersPage />, "/?seller=9");
    expect(await screen.findByText(/^资料上次确认于/)).toBeTruthy();
    cleanup();
    serve(session(["merchant:manage"]), { path: `${base}/9`, body: { ...detail, review: { ...review, suspended: true } } }, { path: `${base}?`, body: { items: [seller], total: 1 } });
    renderPage(<SellersPage />, "/?seller=9");
    expect(await screen.findByText(/^商家没有按时确认资料/)).toBeTruthy();
  });

  it("运营能邀请商家，看不到审核按钮", async () => {
    serve(
      session(["merchant:manage"]),
      { method: "POST", path: base, body: detail },
      { path: `${base}/9`, body: detail },
      { path: `${base}?`, body: { items: [seller], total: 1 } },
    );
    renderPage(<SellersPage />, "/?seller=9");
    expect(await screen.findByText("取消邀请")).toBeTruthy();
    expect(screen.queryByText("审核通过")).toBeNull();
    expect(screen.queryByText("查看完整账号")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "邀请商家" }));
    const name = await screen.findByLabelText("商家名称");
    const dialog = (name.closest('[role="dialog"]') ?? (await lastDialog())) as HTMLElement;
    fireEvent.change(name, { target: { value: "Beta" } });
    fireEvent.change(within(dialog).getByLabelText("店长姓名"), { target: { value: "Bo" } });
    fireEvent.change(within(dialog).getByLabelText("店长邮箱"), { target: { value: "bo@example.test" } });
    fireEvent.click(within(dialog).getByRole("button", { name: OK }));
    await waitFor(() =>
      expect(posts()[0]?.body).toEqual({ sellerName: "Beta", cooperationMode: "CONSIGNMENT", ownerName: "Bo", ownerEmail: "bo@example.test" }),
    );
  });
});
