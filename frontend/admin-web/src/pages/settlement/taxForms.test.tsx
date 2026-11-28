import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, pick, renderPage, serve } from "../../test-utils";
import { TaxConfigPage, thresholdsToJson } from "./TaxConfigPage";
import { registeredStates, stateList } from "./TaxTables";

const okButton = async () => {
  const all = await screen.findAllByRole("button", { name: /确\s*定|OK/ });
  return all[all.length - 1];
};

/** 税务配置的 JSON 输入改为表单（变更 5-#798）：前端组装回原格式，接口不变。 */
describe("税务配置：结构化表单", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("已登记州、运费计税州与阈值的格式往返", () => {
    expect(registeredStates.serialize(registeredStates.parse('[{"state":"NJ","effectiveDate":"2027-01-04"}]'))).toBe(
      '[{"state":"NJ","effectiveDate":"2027-01-04"}]',
    );
    expect(registeredStates.serialize([{ state: "", effectiveDate: "" }])).toBe("[]");
    expect(stateList.parse("AR, ct,,DC")).toEqual(["AR", "CT", "DC"]);
    expect(stateList.serialize(["AR", "CT", "AR"])).toBe("AR,CT");
    const original = '{"defaultSales":"100000","defaultOrders":200,"nearRatio":"0.8","states":{"CA":{"sales":"500000"}},"note":"x"}';
    expect(
      JSON.parse(
        thresholdsToJson(original, {
          defaultSales: "100000",
          defaultOrders: null,
          nearPercent: 85,
          states: [{ state: "CA", sales: "500000" }, { state: "NY", sales: "500000", orders: 100 }],
        }),
      ),
    ).toEqual({ defaultSales: "100000", nearRatio: "0.85", states: { CA: { sales: "500000" }, NY: { sales: "500000", orders: 100 } }, note: "x" });
  });

  it("高级 JSON 编辑框解析失败时标红并禁止保存", async () => {
    serve(
      { path: "/api/admin/v1/tax/settings", body: { stripeEnabled: false, stripeVersion: 0, settings: [{ key: "tax.registered-states", value: "[]", version: 1 }] } },
      { path: "/api/admin/v1/tax/nexus", body: { rows: [] } },
    );
    renderPage(<TaxConfigPage />);
    fireEvent.click(await screen.findByText("高级：编辑 JSON"));
    const editor = await screen.findByLabelText("tax.registered-states");
    const panel = editor.closest(".ant-collapse-item") as HTMLElement;
    fireEvent.change(editor, { target: { value: '[{"state":"NJ"' } });
    expect(within(panel).getByText("不是合法的 JSON，请检查括号、引号与逗号")).toBeTruthy();
    expect((within(panel).getByRole("button", { name: /保\s*存/ }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("运费计税州用多选保存为逗号分隔；阈值表单保存为原 JSON 结构", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/tax/settings/", body: {} },
      {
        path: "/api/admin/v1/tax/settings",
        body: {
          stripeEnabled: false,
          stripeVersion: 0,
          settings: [
            { key: "tax.fallback.freight-taxable-states", value: "AR,CT", version: 3 },
            { key: "tax.nexus.thresholds", value: '{"defaultSales":"100000","defaultOrders":200,"nearRatio":"0.8","states":{"CA":{"sales":"500000"}}}', version: 5 },
          ],
        },
      },
      { path: "/api/admin/v1/tax/nexus", body: { rows: [] } },
    );
    renderPage(<TaxConfigPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "备用税率" }));
    await pick("运费随商品计税的州", "AL");
    const freight = screen.getByLabelText("运费随商品计税的州").closest(".ant-space") as HTMLElement;
    fireEvent.click(within(freight.parentElement as HTMLElement).getAllByRole("button", { name: /保\s*存/ }).pop()!);
    fireEvent.click(await okButton());
    await waitFor(() =>
      expect(calls.find((c) => c.method === "PUT" && c.path.endsWith("freight-taxable-states"))?.body).toEqual({ value: "AR,CT,AL", version: 3 }),
    );

    fireEvent.click(screen.getByRole("tab", { name: "阈值" }));
    const ratio = await screen.findByLabelText("提醒比例");
    expect((ratio as HTMLInputElement).value).toBe("80");
    fireEvent.change(ratio, { target: { value: "90" } });
    const form = ratio.closest("form") as HTMLElement;
    fireEvent.click(within(form).getByRole("button", { name: /保\s*存/ }));
    await screen.findAllByText("修改 tax.nexus.thresholds？");
    fireEvent.click(await okButton());
    await waitFor(() => {
      const put = calls.find((c) => c.method === "PUT" && c.path.endsWith("nexus.thresholds"));
      expect(put?.body).toMatchObject({ version: 5 });
      expect(JSON.parse((put?.body as { value: string }).value)).toEqual({
        defaultSales: "100000",
        defaultOrders: 200,
        nearRatio: "0.9",
        states: { CA: { sales: "500000" } },
      });
    }, { timeout: 3000 });
  });
});
