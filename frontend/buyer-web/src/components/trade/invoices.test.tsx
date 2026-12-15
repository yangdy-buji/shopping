import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { createTranslator } from "next-intl";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import zhCN from "../../../messages/zh-CN.json";
import {
  canChangeTitle,
  issuedBlue,
  moneyOf,
  validTaxNo,
  type InvoiceView,
} from "@/lib/invoice";
import { InvoicePanel, MyInvoices } from "./invoices";

/** 买家电子发票（C4-2c1，cn-#45）：申请 / 改抬头、状态与下载、我的发票。 */
vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn() }),
  useSearchParams: () => new URLSearchParams(),
}));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: {
  method: string;
  path: string;
  body?: Record<string, unknown>;
}[] = [];
const serve = (...r: Route[]) => {
  routes = r;
};

beforeEach(() => {
  calls.length = 0;
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({
        method,
        path,
        body: init?.body ? JSON.parse(String(init.body)) : undefined,
      });
      const hit = [...routes]
        .reverse()
        .find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
      return new Response(
        JSON.stringify(
          hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" },
        ),
        {
          status,
          headers: { "content-type": "application/json" },
        },
      );
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const ISSUED: InvoiceView = {
  orderNo: "O1",
  parentOrderNo: "P1",
  status: "ISSUED",
  company: true,
  special: false,
  titleName: "杭州某某科技有限公司",
  taxNo: "91330106MA2XXXXXX1",
  titleChanges: 0,
  records: [
    {
      recordNo: "IVB2",
      type: "BLUE",
      status: "ISSUED",
      invoiceNo: "26330000000000000002",
      amount: { amount: 88.5, currency: "CNY" as never },
      issuedAt: "2026-12-03T02:00:00Z",
      pdfUrl: "https://inv.example/2.pdf",
      ofdUrl: "https://inv.example/2.ofd",
    },
    {
      recordNo: "IVR1",
      type: "RED",
      status: "ISSUED",
      invoiceNo: "26330000000000000009",
    },
    {
      recordNo: "IVB1",
      type: "BLUE",
      status: "REVERSED",
      invoiceNo: "26330000000000000001",
    },
  ],
};

const NOT_FOUND = {
  status: 404,
  body: { code: "INVOICE_NOT_FOUND", message: "The invoice was not found." },
};

describe("发票工具", () => {
  it("可下载的蓝票、能否改抬头、税号与金额", () => {
    expect(issuedBlue(ISSUED).map((r) => r.recordNo)).toEqual(["IVB2"]);
    expect(issuedBlue(null)).toEqual([]);
    expect(canChangeTitle(ISSUED)).toBe(true);
    expect(canChangeTitle({ ...ISSUED, titleChanges: 1 })).toBe(false);
    expect(canChangeTitle({ ...ISSUED, status: "ISSUING" })).toBe(false);
    expect(canChangeTitle({ ...ISSUED, status: "CANCELED" })).toBe(false);
    expect(
      canChangeTitle({ ...ISSUED, status: "PENDING", titleChanges: 3 }),
    ).toBe(true);
    expect(validTaxNo("91330106MA2XXXXXX1")).toBe(true);
    expect(validTaxNo("91330106ma2xxxxxx1")).toBe(false);
    expect(validTaxNo("12345")).toBe(false);
    expect(moneyOf({ amount: 88.5, currency: "CNY" as never })).toEqual({
      amount: "88.50",
      currency: "CNY",
    });
    expect(moneyOf({ amount: 1, currency: { currencyCode: "CNY" } })).toEqual({
      amount: "1.00",
      currency: "CNY",
    });
    expect(moneyOf(undefined)).toBeUndefined();
  });
});

describe("订单详情发票区", () => {
  it("没有申请：个人抬头申请，保存后显示已申请", async () => {
    serve(
      { path: "/api/buyer/v1/invoices/O1", ...NOT_FOUND },
      {
        method: "PUT",
        path: "/api/buyer/v1/invoices/O1",
        body: {
          orderNo: "O1",
          status: "PENDING",
          company: false,
          titleName: "张三",
          titleChanges: 0,
          records: [],
        },
      },
    );
    render(<InvoicePanel orderNo="O1" orderStatus="WAIT_SHIP" />);
    fireEvent.click(
      await screen.findByRole("button", { name: "Request an invoice" }),
    );
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    expect(
      await screen.findByText("Enter a name for the invoice."),
    ).toBeTruthy();
    fireEvent.change(screen.getByLabelText(/^Name/), {
      target: { value: " 张三 " },
    });
    fireEvent.change(screen.getByLabelText(/Email to receive/), {
      target: { value: "bad" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    expect(
      await screen.findByText("Enter a valid email address."),
    ).toBeTruthy();
    fireEvent.change(screen.getByLabelText(/Email to receive/), {
      target: { value: "a@b.cn" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    expect(
      await screen.findByText(/Requested · issued after you confirm receipt/),
    ).toBeTruthy();
    expect(calls.find((c) => c.method === "PUT")?.body).toEqual({
      company: false,
      special: false,
      name: "张三",
      email: "a@b.cn",
    });
  });

  it("单位专票：税号转大写、带开户信息；服务端拒绝时显示原因", async () => {
    serve(
      { path: "/api/buyer/v1/invoices/O1", ...NOT_FOUND },
      {
        method: "PUT",
        path: "/api/buyer/v1/invoices/O1",
        status: 400,
        body: {
          code: "INVOICE_ORDER_NOT_ELIGIBLE",
          message: "该订单暂不能申请开票。",
        },
      },
    );
    render(<InvoicePanel orderNo="O1" orderStatus="SHIPPED" />);
    fireEvent.click(
      await screen.findByRole("button", { name: "Request an invoice" }),
    );
    fireEvent.click(screen.getByLabelText("Company"));
    fireEvent.change(screen.getByLabelText(/Company name/), {
      target: { value: "杭州某某科技有限公司" },
    });
    fireEvent.change(screen.getByLabelText(/Tax ID/), {
      target: { value: "123" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    expect(
      await screen.findByText(/Enter a 15–20 character tax ID/),
    ).toBeTruthy();
    fireEvent.change(screen.getByLabelText(/Tax ID/), {
      target: { value: "91330106ma2xxxxxx1" },
    });
    fireEvent.click(screen.getByLabelText("Special VAT invoice"));
    fireEvent.change(screen.getByLabelText("Registered address"), {
      target: { value: "文三路 1 号" },
    });
    fireEvent.change(screen.getByLabelText("Registered phone"), {
      target: { value: "0571-88888888" },
    });
    fireEvent.change(screen.getByLabelText("Bank"), {
      target: { value: "某某银行" },
    });
    fireEvent.change(screen.getByLabelText("Bank account"), {
      target: { value: "6222000000000000" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    expect(await screen.findByText("该订单暂不能申请开票。")).toBeTruthy();
    expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({
      company: true,
      special: true,
      taxNo: "91330106MA2XXXXXX1",
      address: "文三路 1 号",
      bankAccount: "6222000000000000",
    });
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(
      screen.getByRole("button", { name: "Request an invoice" }),
    ).toBeTruthy();
  });

  it("已开具：状态、抬头、只列有效蓝票的下载；可改一次抬头", async () => {
    serve({ path: "/api/buyer/v1/invoices/O1", body: ISSUED });
    render(<InvoicePanel orderNo="O1" orderStatus="COMPLETED" />);
    expect(await screen.findByText("Issued")).toBeTruthy();
    expect(screen.getByText(/91330106MA2XXXXXX1/)).toBeTruthy();
    expect(screen.getByText("Invoice 26330000000000000002")).toBeTruthy();
    expect(screen.queryByText("Invoice 26330000000000000001")).toBeNull();
    expect(
      screen.getByRole("link", { name: "Download PDF" }).getAttribute("href"),
    ).toBe("https://inv.example/2.pdf");
    expect(screen.getByRole("link", { name: "Download OFD" })).toBeTruthy();
    fireEvent.click(
      screen.getByRole("button", { name: "Change invoice title" }),
    );
    expect(
      (screen.getByLabelText(/Company name/) as HTMLInputElement).value,
    ).toBe("杭州某某科技有限公司");
  });

  it("订单正在取消且没有申请时不显示“申请开票”（cn-trial #6）", async () => {
    serve({ path: "/api/buyer/v1/invoices/O1", ...NOT_FOUND });
    const { container } = render(<InvoicePanel orderNo="O1" orderStatus="WAIT_SHIP" cancelRequested />);
    await waitFor(() => expect(calls.length).toBe(1));
    expect(container.textContent).toBe("");
  });

  it("待付款或已关闭且没有申请时不显示；美国站（接口 404）不显示；其他错误提示", async () => {
    serve({ path: "/api/buyer/v1/invoices/O1", ...NOT_FOUND });
    const { container, unmount } = render(
      <InvoicePanel orderNo="O1" orderStatus="WAIT_PAY" />,
    );
    await waitFor(() => expect(calls.length).toBe(1));
    expect(container.textContent).toBe("");
    unmount();
    serve({
      path: "/api/buyer/v1/invoices/O1",
      status: 404,
      body: { code: "INVOICE_DISABLED", message: "x" },
    });
    const second = render(<InvoicePanel orderNo="O1" orderStatus="SHIPPED" />);
    await waitFor(() => expect(calls.length).toBe(2));
    expect(second.container.textContent).toBe("");
    second.unmount();
    serve({
      path: "/api/buyer/v1/invoices/O1",
      status: 500,
      body: { code: "COMMON_INTERNAL", message: "boom" },
    });
    render(<InvoicePanel orderNo="O1" orderStatus="SHIPPED" />);
    expect(await screen.findByRole("alert")).toBeTruthy();
  });
});

describe("我的发票", () => {
  it("列出申请并链到订单；没有时显示空", async () => {
    serve({
      path: "/api/buyer/v1/invoices",
      body: [
        ISSUED,
        {
          orderNo: "O2",
          status: "FAILED",
          company: false,
          titleName: "张三",
          records: [],
        },
      ],
    });
    const { unmount } = render(<MyInvoices />);
    expect(
      (await screen.findByRole("link", { name: "Order O1" })).getAttribute(
        "href",
      ),
    ).toBe("/orders/O1");
    expect(
      screen.getByText("Issue failed · customer service is handling it"),
    ).toBeTruthy();
    unmount();
    serve({ path: "/api/buyer/v1/invoices", body: [] });
    render(<MyInvoices />);
    expect(
      await screen.findByText(
        "You haven''t requested any invoices.".replace("''", "'"),
      ),
    ).toBeTruthy();
  });

  it("中文文案", () => {
    const t = createTranslator({
      locale: "zh-CN",
      messages: zhCN,
      namespace: "trade.invoices",
    });
    expect(t("status.PENDING")).toBe("已申请 · 确认收货后开具");
    expect(t("invoiceNo", { no: "1" })).toBe("发票号码 1");
  });
});
