import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastCall, lastDialog, renderPage, serve, session } from "../test-utils";
import { InvoicesPage } from "./InvoicesPage";

const api = "/api/seller/v1/invoices";
const cny = (amount: string) => ({ amount, currency: "CNY" });
const title = { name: "杭州买家有限公司", company: true, special: false, taxNo: "91330110MA11111111" };
const row = (over: object) => ({ orderNo: "S1", status: "ISSUING", title, requestedAt: "2026-12-29T00:00:00Z", ...over });
const issued = { recordNo: "R0", invoiceNo: "24332000000000000001", amount: cny("99.00"), fileUrl: "https://files.test/old.pdf" };

beforeEach(() => {
  calls.length = 0;
});

describe("商家开票（#1073）", () => {
  it("上传 PDF 后登记发票号码；号码和文件缺一不可", async () => {
    serve(
      session({ siteCountry: "CN" }),
      { method: "POST", path: `${api}/files`, body: { key: "seller-invoices/1/9/a.pdf", url: "https://files.test/put" } },
      { method: "POST", path: `${api}/R1/issue`, body: {} },
      { path: api, body: { items: [row({ task: { recordNo: "R1", red: false, amount: cny("99.00"), lines: [{ name: "茶杯", quantity: 2, amount: cny("99.00") }] } })], total: 1 } },
    );
    const serveFetch = globalThis.fetch;
    const put = vi.fn();
    vi.stubGlobal("fetch", (url: string, init?: RequestInit) => (init?.method === "PUT" ? (put(url), Promise.resolve(new Response(null, { status: 200 }))) : serveFetch(url, init)));
    renderPage(<InvoicesPage />);
    fireEvent.click(await screen.findByRole("button", { name: "登记发票" }));
    const dialog = await lastDialog();
    expect(within(dialog).getByText("91330110MA11111111")).toBeTruthy();
    expect(within(dialog).getByText(/茶杯 × 2/)).toBeTruthy();
    const save = within(dialog).getByRole("button", { name: /保\s*存/ }) as HTMLButtonElement;
    fireEvent.change(within(dialog).getByLabelText("发票号码"), { target: { value: " 24332000000000000002 " } });
    expect(save.disabled).toBe(true);
    fireEvent.change(dialog.querySelector("input[type=file]")!, { target: { files: [new File(["%PDF-1.7"], "a.pdf", { type: "application/pdf" })] } });
    await waitFor(() => expect(save.disabled).toBe(false));
    fireEvent.click(save);
    await waitFor(() => expect(lastCall("POST", "/invoices/R1/issue")?.body).toEqual({ invoiceNo: "24332000000000000002", fileKey: "seller-invoices/1/9/a.pdf" }));
    expect(put).toHaveBeenCalledWith("https://files.test/put");
  });

  it("退款后只登记红字发票号码，并列出原发票号码", async () => {
    serve(session({ siteCountry: "CN" }), { method: "POST", path: `${api}/R2/red`, body: {} }, { path: api, body: { items: [row({ status: "RED_MANUAL", issued, task: { recordNo: "R2", red: true, amount: cny("99.00"), lines: [] } })], total: 1 } });
    renderPage(<InvoicesPage />);
    fireEvent.click(await screen.findByRole("button", { name: "登记红字发票" }));
    const dialog = await lastDialog();
    expect(within(dialog).getByText(issued.invoiceNo)).toBeTruthy();
    expect(dialog.querySelector("input[type=file]")).toBeNull();
    fireEvent.change(within(dialog).getByLabelText("红字发票号码"), { target: { value: "24332000000000000003" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(lastCall("POST", "/invoices/R2/red")?.body).toEqual({ redInvoiceNo: "24332000000000000003" }));
  });

  it("已开具的可以查看和更正，更正须重新上传文件", async () => {
    serve(session({ siteCountry: "CN" }), { path: api, body: { items: [row({ status: "ISSUED", issued })], total: 1 } });
    renderPage(<InvoicesPage />, "/?view=all");
    expect((await screen.findByRole("link", { name: /查\s*看/ })).getAttribute("href")).toBe(issued.fileUrl);
    fireEvent.click(screen.getByRole("button", { name: /更\s*正/ }));
    const dialog = await lastDialog();
    expect((within(dialog).getByLabelText("发票号码") as HTMLInputElement).value).toBe(issued.invoiceNo);
    expect((within(dialog).getByRole("button", { name: /保\s*存/ }) as HTMLButtonElement).disabled).toBe(true);
    vi.unstubAllGlobals();
  });
});
