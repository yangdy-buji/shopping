import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createTranslator } from "next-intl";
import zhCN from "../../../messages/zh-CN.json";
import { testT } from "@/test/i18n";
import { credentialStatusText, refundPolicyText, validToText, voucherStatusText } from "@/lib/vouchers";
import { CodeList, MyVouchers, OrderVirtualSection, VoucherDetailView } from "./vouchers";

const router = { replace: vi.fn(), push: vi.fn(), refresh: vi.fn() };
vi.mock("next/navigation", () => ({ useRouter: () => router, useSearchParams: () => new URLSearchParams() }));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: Record<string, unknown> }[] = [];

function serve(...r: Route[]) {
  routes = r;
}

beforeEach(() => {
  calls.length = 0;
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      const hit = [...routes].reverse().find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status,
        headers: { "content-type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const voucher = {
  voucherNo: "VC1",
  orderNo: "S1",
  itemId: "11",
  title: "4-Wash Pass",
  totalUses: 4,
  usedUses: 1,
  remainingUses: 3,
  frozenUses: 0,
  refundedUses: 0,
  expiredUses: 0,
  status: "PARTIALLY_USED",
  refunding: false,
  redeemable: true,
  validFrom: "2026-11-01T00:00:00Z",
  validTo: "2026-12-01T07:59:59Z",
  allStores: false,
  refundPolicy: "EXPIRE_AUTO_REFUND",
  createdAt: "2026-11-01T00:00:00Z",
};

describe("文案", () => {
  it("券状态、退款政策、凭证状态与到期日", () => {
    expect(voucherStatusText(voucher, testT("lib.vouchers"))).toBe("3 of 4 uses left");
    expect(voucherStatusText({ ...voucher, refunding: true }, testT("lib.vouchers"))).toBe("Refund in progress");
    expect(voucherStatusText({ ...voucher, status: "EXPIRED" }, testT("lib.vouchers"))).toBe("Expired");
    expect(refundPolicyText("NON_REFUNDABLE", testT("lib.vouchers"))).toBe("Non-refundable.");
    expect(refundPolicyText(undefined, testT("lib.vouchers"))).toContain("refunded automatically");
    expect(credentialStatusText({ status: "SENT" }, testT("lib.vouchers"))).toBe("Not viewed yet");
    expect(validToText("2026-12-01T07:59:59Z", testT("lib.vouchers"))).toBe("Valid until Nov 30, 2026");
  });
});

describe("我的服务券", () => {
  it("按页签加载，切换页签重新请求", async () => {
    serve({ path: "/api/buyer/v1/vouchers?tab=ACTIVE", body: { items: [voucher], total: 1, page: 1, size: 20 } }, {
      path: "/api/buyer/v1/vouchers?tab=USED",
      body: { items: [], total: 0, page: 1, size: 20 },
    });
    render(<MyVouchers />);
    expect(await screen.findByText("4-Wash Pass")).toBeTruthy();
    expect(screen.getByRole("link", { name: "Use voucher" }).getAttribute("href")).toBe("/account/vouchers/VC1");
    fireEvent.click(screen.getByRole("tab", { name: "Used" }));
    expect(await screen.findByText("No vouchers here")).toBeTruthy();
  });
});

describe("券详情", () => {
  it("动态二维码与备用码、门店与核销记录、退款入口", async () => {
    serve(
      {
        path: "/api/buyer/v1/vouchers/VC1",
        body: {
          voucher,
          stores: [{ id: "1", name: "Oakland", address: "1 Main St, Oakland, CA 94607", timezone: "America/Los_Angeles" }],
          redemptions: [
            { redemptionNo: "RD1", storeName: "Oakland", uses: 1, redeemedAt: "2026-11-02T00:00:00Z" },
            { redemptionNo: "RD2", uses: 2, redeemedAt: "2026-11-03T00:00:00Z" },
            { redemptionNo: "RD3", storeName: "Berkeley", redeemedAt: "2026-11-04T00:00:00Z" },
          ],
        },
      },
      {
        method: "POST",
        path: "/api/buyer/v1/vouchers/VC1/redeem-token",
        body: { voucherNo: "VC1", token: "abc.def", expiresAt: "2026-11-03T00:01:30Z", backupCode: "12345678", refreshAfterSeconds: 60 },
      },
    );
    render(<VoucherDetailView voucherNo="VC1" />);
    expect(await screen.findByRole("img", { name: "QR code to show at the store" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /show backup code/i }));
    expect(screen.getByText("12345678")).toBeTruthy();
    expect(screen.getByText(/Oakland — 1 Main St/)).toBeTruthy();
    expect(screen.getByText(/1 use at Oakland/)).toBeTruthy();
    expect(screen.getByText(/2 uses at the store/)).toBeTruthy();
    expect(screen.getByText(/0 uses at Berkeley/)).toBeTruthy();
    expect(screen.getByRole("link", { name: "Refund unused uses" }).getAttribute("href")).toBe("/orders/S1/return?item=11");
  });
});

describe("核销记录文案", () => {
  it("整句按语言出：英文按次数单复数，中文不拼英文复数后缀", () => {
    const en = testT("vouchers.vouchers") as unknown as (k: string, v?: Record<string, unknown>) => string;
    expect(en("usedAt", { uses: 1, store: "Oakland" })).toBe(" · 1 use at Oakland");
    expect(en("usedAt", { uses: 2, store: "Oakland" })).toBe(" · 2 uses at Oakland");
    const zh = createTranslator({ locale: "zh-CN", messages: zhCN, namespace: "vouchers.vouchers" });
    expect(zh("usedAt", { uses: 2, store: "西湖店" })).toBe(" · 在西湖店使用 2 次");
    expect(zh("storeFallback")).toBe("门店");
  });
});

describe("凭证", () => {
  it("二次验证后查看：未查看的先确认", async () => {
    serve(
      { method: "POST", path: "/api/buyer/v1/auth/step-up/start", body: { challengeId: "9", maskedEmail: "v***@example.com", cooldownSeconds: 60 } },
      { method: "POST", path: "/api/buyer/v1/auth/step-up/verify", body: { verificationToken: "tok", expiresAt: "2026-11-03T00:10:00Z" } },
      { method: "POST", path: "/api/buyer/v1/credentials/CD1/view", body: { deliveryNo: "CD1", title: "Game Key", secret: "KEY-123", viewCount: 1 } },
    );
    render(
      <CodeList items={[{ deliveryNo: "CD1", orderNo: "S2", itemId: "21", title: "Game Key", status: "SENT", viewable: true }]} />,
    );
    fireEvent.click(screen.getByRole("button", { name: "Send verification code" }));
    fireEvent.change(await screen.findByLabelText("Verification code"), { target: { value: "123456" } });
    fireEvent.click(screen.getByRole("button", { name: "Verify" }));
    fireEvent.click(await screen.findByRole("button", { name: "View code" }));
    fireEvent.click(screen.getByRole("button", { name: "Show code" }));
    expect(await screen.findByText("KEY-123")).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/view"))?.body).toEqual({ verificationToken: "tok" });
  });

  it("订单详情：有券显示券，无券无凭证不显示", async () => {
    serve(
      { path: "/api/buyer/v1/orders/S1/vouchers", body: [voucher] },
      { path: "/api/buyer/v1/orders/S1/credentials", body: [] },
    );
    render(<OrderVirtualSection orderNo="S1" />);
    await waitFor(() => expect(screen.getByRole("region", { name: "Vouchers" })).toBeTruthy());
    expect(screen.queryByRole("region", { name: "Digital codes" })).toBeNull();
  });
});
