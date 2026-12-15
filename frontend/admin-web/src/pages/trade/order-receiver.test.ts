import { describe, expect, it } from "vitest";
import { paymentBriefText, receiverAddressText } from "./OrdersPage";

/** 后台订单详情的地址与支付方式（cn-trial 走查 2026-12-14）。 */
describe("订单详情的地址与支付方式", () => {
  it("中国站地址不再重复省份、没有邮编不显示 null", () => {
    expect(receiverAddressText({ address: "浙江省 杭州市 西湖区 文三路 100 号", state: "浙江省", zip: null }, true)).toBe(
      "浙江省 杭州市 西湖区 文三路 100 号",
    );
    expect(receiverAddressText({ address: "***", state: "浙江省", zip: "***" }, true)).toBe("*** 浙江省 ***");
  });

  it("美国站照旧带州与邮编", () => {
    expect(receiverAddressText({ address: "1 Main, Austin", state: "TX", zip: "73301" }, false)).toBe("1 Main, Austin TX 73301");
    expect(receiverAddressText(null, false)).toBe("—");
  });

  it("微信支付、支付宝显示中文名，卡号摘要原样", () => {
    expect(paymentBriefText("Wechat Pay")).toBe("微信支付");
    expect(paymentBriefText("Alipay")).toBe("支付宝");
    expect(paymentBriefText("Visa •••• 4242")).toBe("Visa •••• 4242");
  });
});
