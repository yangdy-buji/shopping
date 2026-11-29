import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { FreightTemplatesPage, toRules } from "./FreightTemplatesPage";

const usd = (amount: string) => ({ amount, currency: "USD" });
const templates = [
  {
    templateId: "1", name: "Standard shipping", deliveryBy: "PLATFORM", chargeMode: "BY_WEIGHT", isDefault: true, status: "ACTIVE", version: 2,
    rules: [
      { serviceLevel: "STANDARD", regionType: "ALL", regionCodes: [], undeliverable: false, firstUnit: "16", firstFee: usd("5.99"), additionalUnit: "16", additionalFee: usd("1.00"), priority: 10 },
      { serviceLevel: "STANDARD", regionType: "STATE", regionCodes: ["AK", "HI"], undeliverable: false, firstUnit: "16", firstFee: usd("12.99"), additionalUnit: "16", additionalFee: usd("2.00"), priority: 1 },
      { serviceLevel: "EXPEDITED", regionType: "STATE", regionCodes: ["AE"], undeliverable: true, firstUnit: "16", firstFee: usd("0.00"), additionalUnit: "0", additionalFee: usd("0.00"), priority: 2 },
    ],
  },
  {
    templateId: "2", name: "Per item", deliveryBy: "SELLER", chargeMode: "BY_QUANTITY", isDefault: false, status: "ACTIVE", version: 0,
    rules: [{ serviceLevel: "STANDARD", regionType: "ALL", undeliverable: false, firstUnit: "1", firstFee: usd("3.00"), additionalUnit: "0", additionalFee: usd("0.00"), priority: 1 }],
  },
  { templateId: "3", name: "Old", deliveryBy: "PLATFORM", chargeMode: "FIXED", isDefault: false, status: "DISABLED", version: 1, rules: [] },
];

describe("运费模板", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("表单行转规则：州代码大写、按行序排优先级、空费用为 0", () => {
    expect(
      toRules([
        { serviceLevel: "STANDARD", regionType: "STATE", regionCodes: "ak, hi", firstUnit: "16", firstFee: "12.99" },
        { serviceLevel: "STANDARD", regionType: "ALL", firstUnit: "16", undeliverable: true },
      ]),
    ).toEqual([
      { serviceLevel: "STANDARD", regionType: "STATE", regionCodes: ["AK", "HI"], undeliverable: false, firstUnit: "16", firstFee: usd("12.99"), additionalUnit: "0", additionalFee: usd("0"), priority: 1 },
      { serviceLevel: "STANDARD", regionType: "ALL", regionCodes: undefined, undeliverable: true, firstUnit: "16", firstFee: usd("0"), additionalUnit: "0", additionalFee: usd("0"), priority: 2 },
    ]);
  });

  it("列表按优先级展示规则，默认模板不能停用，停用需确认", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/fulfillment/freight-templates/2/disable", status: 204 },
      { path: "/api/admin/v1/fulfillment/freight-templates", body: templates },
    );
    renderPage(<FreightTemplatesPage />);
    expect(await screen.findByText("Standard shipping")).toBeTruthy();
    expect(screen.getByText("标准 · AK/HI：首 16 oz $12.99，每续 16 oz 加 $2.00")).toBeTruthy();
    expect(screen.getByText("加急 · AE：不配送")).toBeTruthy();
    expect(screen.getByText("商家配送")).toBeTruthy();
    // 停用模板的状态 Tag（操作列“停用”改为链接按钮后文字不再加空格，同名文字有多处）
    expect(screen.getAllByText("停用").some((e) => e.classList.contains("ant-tag"))).toBe(true);
    const stopButtons = screen.getAllByRole("button", { name: /停\s*用/ });
    expect((stopButtons[0] as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(stopButtons[1]);
    fireEvent.click(await screen.findByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/2/disable"))).toBe(true));
  });

  it("新建模板默认带一条兜底规则，可添加州规则后保存", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/fulfillment/freight-templates", body: { templateId: "9" } },
      { path: "/api/admin/v1/fulfillment/freight-templates", body: templates },
    );
    renderPage(<FreightTemplatesPage />);
    await screen.findByText("Standard shipping");
    fireEvent.click(screen.getByRole("button", { name: "新建模板" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("名称"), { target: { value: "Heavy" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "添加规则" }));
    const states = within(dialog).getAllByLabelText("州");
    fireEvent.change(states[1], { target: { value: "AK" } });
    fireEvent.click(within(dialog).getAllByRole("checkbox", { name: "不配送" })[1]);
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    const body = calls.find((c) => c.method === "POST")!.body as { rules: { regionType: string; regionCodes?: string[]; undeliverable: boolean }[] };
    expect(body).toMatchObject({ name: "Heavy", deliveryBy: "PLATFORM", chargeMode: "BY_WEIGHT", isDefault: false });
    expect(body.rules[0]).toMatchObject({ regionType: "ALL", firstFee: usd("5.99") });
    expect(body.rules[1]).toMatchObject({ regionType: "STATE", regionCodes: ["AK"], undeliverable: true });
  });

  it("编辑带版本号，删除规则；保存失败提示错误", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/fulfillment/freight-templates/1", status: 409, body: { code: "FUL_FREIGHT_TEMPLATE_CONFLICT", message: "The shipping template was modified." } },
      { path: "/api/admin/v1/fulfillment/freight-templates", body: templates },
    );
    renderPage(<FreightTemplatesPage />);
    await screen.findByText("Standard shipping");
    fireEvent.click(screen.getAllByRole("button", { name: /编\s*辑/ })[0]);
    const dialog = await lastDialog();
    expect((within(dialog).getAllByLabelText("州")[0] as HTMLInputElement).value).toBe("AK, HI");
    fireEvent.click(within(dialog).getAllByRole("button", { name: /删\s*除/ })[2]);
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    expect(await screen.findByText("The shipping template was modified.")).toBeTruthy();
    const body = calls.find((c) => c.method === "PUT")!.body as { version: number; rules: unknown[] };
    expect(body.version).toBe(2);
    expect(body.rules).toHaveLength(2);
  });
});
