import {
  cleanup,
  fireEvent,
  screen,
  waitFor,
  within,
} from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { TaxConfigPage } from "./TaxConfigPage";
import { inclusiveRates } from "./TaxTables";
import { InvoicesPage } from "../trade/InvoicesPage";
import { pendingRedRecords } from "../trade/invoiceApi";
import { ShippingUploadsPage } from "../payment/ShippingUploadsPage";

/** 中国站后台页（C4-2d1，cn-#46）：价内税税率表、电子发票人工处理、小程序发货信息上传失败列表。 */
const okButton = async () => {
  const all = await screen.findAllByRole("button", { name: /确\s*定|OK/ });
  return all[all.length - 1];
};
const session = (permissions: string[]) => ({
  path: "/api/admin/v1/session",
  body: { accountId: "1", permissions },
});

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("价内税税率表", () => {
  it("编码=小数税率 ↔ 百分数表格，按字符串换算", () => {
    expect(
      inclusiveRates.parse("1090511010000000000=0.13, SHIPPING=0.09,X=0.065"),
    ).toEqual([
      { code: "1090511010000000000", rate: "13" },
      { code: "SHIPPING", rate: "9" },
      { code: "X", rate: "6.5" },
    ]);
    expect(inclusiveRates.parse("")).toEqual([]);
    expect(() => inclusiveRates.parse("=0.13")).toThrow();
    expect(
      inclusiveRates.serialize([
        { code: " 1090511010000000000 ", rate: "13" },
        { code: "shipping", rate: "9" },
        { code: "x", rate: "0.5" },
        { code: "", rate: "6" },
        { code: "Y", rate: "abc" },
      ]),
    ).toBe("1090511010000000000=0.13,SHIPPING=0.09,X=0.005,Y=abc");
  });

  it("页签里添加一行后保存为运行参数原格式", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/tax/settings/", body: {} },
      {
        path: "/api/admin/v1/tax/settings",
        body: {
          stripeEnabled: false,
          stripeVersion: 0,
          settings: [
            {
              key: "tax.cn-inclusive.rates",
              value: "SHIPPING=0.09",
              version: 2,
            },
          ],
        },
      },
      { path: "/api/admin/v1/tax/nexus", body: { rows: [] } },
    );
    renderPage(<TaxConfigPage />);
    fireEvent.click(
      await screen.findByRole("tab", { name: "价内税税率（中国站）" }),
    );
    expect(
      (screen.getAllByLabelText(/^税率 %/)[0] as HTMLInputElement).value,
    ).toBe("9");
    fireEvent.click(screen.getByRole("button", { name: "添加一行" }));
    const codes = screen.getAllByLabelText(/^税收分类编码/);
    fireEvent.change(codes[codes.length - 1], {
      target: { value: "1090511010000000000" },
    });
    const rates = screen.getAllByLabelText(/^税率 %/);
    fireEvent.change(rates[rates.length - 1], { target: { value: "13" } });
    const panel = screen.getByRole("tabpanel");
    fireEvent.click(
      within(panel)
        .getAllByRole("button", { name: /保\s*存/ })
        .pop()!,
    );
    fireEvent.click(await okButton());
    await waitFor(() =>
      expect(calls.find((c) => c.method === "PUT")).toMatchObject({
        path: "/api/admin/v1/tax/settings/tax.cn-inclusive.rates",
        body: { value: "SHIPPING=0.09,1090511010000000000=0.13", version: 2 },
      }),
    );
  });
});

const invoice = (over: Record<string, unknown> = {}) => ({
  orderNo: "O1",
  parentOrderNo: "P1",
  status: "FAILED",
  company: true,
  special: false,
  titleName: "杭州某某***公司",
  failReason: "TAX_CODE_MISSING",
  createdAt: "2026-12-01T00:00:00Z",
  records: [
    {
      recordNo: "R1",
      type: "BLUE",
      status: "FAILED",
      amount: { amount: 99, currency: "CNY" },
      attempts: 3,
    },
  ],
  ...over,
});
const redManual = invoice({
  orderNo: "O2",
  status: "RED_MANUAL",
  failReason: null,
  records: [
    {
      recordNo: "R2",
      type: "BLUE",
      status: "ISSUED",
      invoiceNo: "2633",
      attempts: 1,
    },
    {
      recordNo: "R3",
      type: "RED",
      originalRecordNo: "R2",
      status: "RED_MANUAL",
      attempts: 0,
    },
  ],
});

describe("电子发票人工处理", () => {
  it("待人工红冲只认红票的 RED_MANUAL 记录", () => {
    expect(
      pendingRedRecords(redManual as never).map((r) => r.recordNo),
    ).toEqual(["R3"]);
    expect(pendingRedRecords(invoice() as never)).toEqual([]);
  });

  it("缺省列出待人工处理并可重试；切到待人工红冲回填红票号码", async () => {
    serve(
      session(["trade:order:read", "trade:order:operate"]),
      {
        method: "POST",
        path: "/api/admin/v1/invoices/O1/retry",
        body: invoice({ status: "ISSUING" }),
      },
      {
        method: "POST",
        path: "/api/admin/v1/invoices/records/R3/manual-red",
        body: invoice({ orderNo: "O2", status: "PENDING" }),
      },
      { path: "/api/admin/v1/invoices?status=RED_MANUAL", body: [redManual] },
      { path: "/api/admin/v1/invoices", body: [invoice()] },
    );
    renderPage(<InvoicesPage />, "/trade/invoices");
    expect(await screen.findByText("TAX_CODE_MISSING")).toBeTruthy();
    expect(calls.some((c) => c.path.includes("status=FAILED"))).toBe(true);
    // 重试开票先确认（外部 review 2026-12-19）：确认前不发请求
    fireEvent.click(await screen.findByRole("button", { name: /^重\s*试$/ }));
    expect(await screen.findByText("重新提交开票？")).toBeTruthy();
    expect(calls.some((c) => c.path.endsWith("/invoices/O1/retry"))).toBe(false);
    fireEvent.click(screen.getByRole("button", { name: "确认重试" }));
    expect(
      await screen.findByText("已重新提交，当前状态：开具中"),
    ).toBeTruthy();
    expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/invoices/O1/retry"))).toBe(true);

    fireEvent.click(
      screen.getByText("待人工红冲", { selector: ".ant-segmented-item-label" }),
    );
    fireEvent.click(
      await screen.findByRole("button", { name: "回填红票号码" }),
    );
    const dialog = await lastDialog();
    const ok = within(dialog).getByRole("button", { name: /确\s?认/ });
    expect((ok as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(within(dialog).getByLabelText("红票号码"), {
      target: { value: " 9988 " },
    });
    fireEvent.click(ok);
    await waitFor(() =>
      expect(
        calls.find((c) => c.path.endsWith("/records/R3/manual-red"))?.body,
      ).toEqual({ redInvoiceNo: "9988" }),
    );
  });

  it("按子单号查全部状态；只读权限不显示操作；美国站提示未开电子发票", async () => {
    serve(session(["trade:order:read"]), {
      path: "/api/admin/v1/invoices",
      body: [invoice()],
    });
    renderPage(<InvoicesPage />, "/trade/invoices");
    await screen.findByText("TAX_CODE_MISSING");
    expect(screen.queryByRole("button", { name: /重\s*试/ })).toBeNull();
    fireEvent.change(screen.getByLabelText("子单号"), {
      target: { value: " O1 " },
    });
    fireEvent.keyDown(screen.getByLabelText("子单号"), {
      key: "Enter",
      code: "Enter",
      keyCode: 13,
    });
    await waitFor(() =>
      expect(
        calls.some(
          (c) => c.path.includes("status=ALL") && c.path.includes("orderNo=O1"),
        ),
      ).toBe(true),
    );
    cleanup();
    serve(session(["trade:order:read"]), {
      path: "/api/admin/v1/invoices",
      status: 404,
      body: {
        code: "INVOICE_DISABLED",
        message: "Invoices are not available on this site.",
      },
    });
    renderPage(<InvoicesPage />, "/trade/invoices");
    expect(await screen.findByText("本站点未开电子发票")).toBeTruthy();
  });
});

describe("小程序发货信息上传", () => {
  const upload = {
    txnNo: "T1",
    parentOrderNo: "P1",
    status: "FAILED",
    attempts: 5,
    packageCount: 1,
    lastCode: "10060001",
    lastMessage: "express code",
  };

  it("缺省列出失败记录，有处理权限时可重新上传", async () => {
    serve(
      session(["payment:read", "payment:refund:exception"]),
      {
        method: "POST",
        path: "/api/admin/v1/payment/shipping-uploads/T1/retry",
        body: { ...upload, status: "UPLOADED" },
      },
      { path: "/api/admin/v1/payment/shipping-uploads", body: [upload] },
    );
    renderPage(<ShippingUploadsPage />, "/payment/shipping-uploads");
    expect(await screen.findByText("10060001 express code")).toBeTruthy();
    expect(calls.some((c) => c.path.includes("status=FAILED"))).toBe(true);
    fireEvent.click(await screen.findByRole("button", { name: "重新上传" }));
    expect(
      await screen.findByText("已重新上传，当前状态：已上传"),
    ).toBeTruthy();
  });

  it("只有查看权限不显示重新上传；加载失败给出提示", async () => {
    serve(session(["payment:read"]), {
      path: "/api/admin/v1/payment/shipping-uploads",
      body: [upload],
    });
    renderPage(<ShippingUploadsPage />, "/payment/shipping-uploads");
    await screen.findByText("10060001 express code");
    expect(screen.queryByRole("button", { name: "重新上传" })).toBeNull();
    cleanup();
    serve(session(["payment:read"]), {
      path: "/api/admin/v1/payment/shipping-uploads",
      status: 500,
      body: { code: "COMMON_INTERNAL", message: "boom" },
    });
    renderPage(<ShippingUploadsPage />, "/payment/shipping-uploads");
    expect(await screen.findByText("boom")).toBeTruthy();
  });
});
