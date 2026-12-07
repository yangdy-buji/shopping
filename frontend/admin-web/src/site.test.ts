import { describe, expect, it } from "vitest";
import { currencyPrefix, moneyText, siteCurrency } from "./site";

/** 公共金额展示（全局 review H10）：按金额自带的币种显示，不写死美元。 */
describe("moneyText", () => {
  it("按金额对象的币种加前缀，金额原样显示", () => {
    expect(moneyText({ amount: "12.50", currency: "USD" })).toBe("$12.50");
    expect(moneyText({ amount: "12.50", currency: "CNY" })).toBe("¥12.50");
    expect(moneyText({ amount: "12.50", currency: "EUR" })).toBe("EUR 12.50");
  });

  it("空值显示占位符，占位符可指定", () => {
    expect(moneyText(undefined)).toBe("—");
    expect(moneyText(null)).toBe("—");
    expect(moneyText({ currency: "CNY" })).toBe("—");
    expect(moneyText({ amount: "" }, "-")).toBe("-");
  });

  it("没带币种时用调用方给的站点币种；都没有只显示数字", () => {
    expect(moneyText({ amount: "8.00" }, "—", siteCurrency(true))).toBe("¥8.00");
    expect(moneyText({ amount: "8.00" }, "—", siteCurrency(false))).toBe("$8.00");
    expect(moneyText({ amount: "8.00", currency: "USD" }, "—", "CNY")).toBe("$8.00");
    expect(moneyText({ amount: "8.00" })).toBe("8.00");
  });

  it("币种前缀", () => {
    expect(currencyPrefix("USD")).toBe("$");
    expect(currencyPrefix("CNY")).toBe("¥");
    expect(currencyPrefix("JPY")).toBe("JPY ");
  });
});
