import { describe, expect, it } from "vitest";
import { DEFAULT_BUSINESS_ZONE, businessDayOf, businessDayStart, currencyPrefix, moneyText, siteCurrency } from "./site";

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

/** 站点业务日（变更 iteration-5 #919）：按会话给的时区算日期，不写死洛杉矶。 */
describe("businessDayOf", () => {
  it("同一时刻在美国站与中国站是不同的业务日", () => {
    const at = Date.parse("2026-12-11T20:00:00Z");
    expect(businessDayOf(at)).toBe("2026-12-11");
    expect(businessDayOf(at, DEFAULT_BUSINESS_ZONE)).toBe("2026-12-11");
    expect(businessDayOf(at, "Asia/Shanghai")).toBe("2026-12-12");
  });
});

describe("businessDayStart", () => {
  it("业务日 0 点换成 UTC 时刻：洛杉矶冬令时 / 夏令时、上海", () => {
    expect(businessDayStart("2026-12-18").toISOString()).toBe("2026-12-18T08:00:00.000Z");
    expect(businessDayStart("2026-07-01").toISOString()).toBe("2026-07-01T07:00:00.000Z");
    expect(businessDayStart("2026-03-08").toISOString()).toBe("2026-03-08T08:00:00.000Z");
    expect(businessDayStart("2026-12-18", "Asia/Shanghai").toISOString()).toBe("2026-12-17T16:00:00.000Z");
  });
});
