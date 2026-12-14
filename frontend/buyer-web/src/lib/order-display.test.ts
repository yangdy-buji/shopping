import { describe, expect, it } from "vitest";
import { createTranslator } from "next-intl";
import zh from "../../messages/zh-CN.json";
import { testT } from "@/test/i18n";
import { formatReceiver } from "./address";
import { paymentBriefText } from "./payment-methods";
import { timelineKey } from "@/components/trade/order-detail-view";

/** 订单详情与收据的中国站显示（cn-trial 走查 2026-12-14）：地址带区县、支付方式与时间线按页面语言。 */
describe("订单详情与收据的显示", () => {
  const cn = {
    name: "测试买家",
    line1: "文三路 100 号",
    city: "杭州市",
    state: "浙江省",
    district: "西湖区",
    country: "CN",
  };

  it("中国地址按“收货人，省 市 区 详细地址”，没有邮编也不留空位；收据不带街道", () => {
    expect(formatReceiver(cn)).toBe("测试买家，浙江省 杭州市 西湖区 文三路 100 号");
    expect(formatReceiver(cn, false)).toBe("测试买家，浙江省 杭州市 西湖区");
  });

  it("美国地址保持原样", () => {
    const us = { name: "Ann Buyer", line1: "1 Main St", city: "Austin", state: "TX", zip: "73301", country: "US" };
    expect(formatReceiver(us)).toBe("Ann Buyer, 1 Main St, Austin, TX 73301");
    expect(formatReceiver(us, false)).toBe("Ann Buyer, Austin, TX 73301");
  });

  it("微信支付、支付宝按页面语言显示（含旧订单存的 “Wechat Pay”），卡号摘要原样", () => {
    const en = testT("lib.paymentMethods");
    const zt = createTranslator({ locale: "zh-CN", messages: zh, namespace: "lib.paymentMethods" }) as never;
    expect(paymentBriefText("Wechat Pay", en)).toBe("WeChat Pay");
    expect(paymentBriefText("Wechat Pay", zt)).toBe("微信支付");
    expect(paymentBriefText("WeChat Pay", zt)).toBe("微信支付");
    expect(paymentBriefText("Alipay", zt)).toBe("支付宝");
    expect(paymentBriefText("Visa •••• 4242", zt)).toBe("Visa •••• 4242");
  });

  it("时间线标签映射到文案 key，中文站显示中文", () => {
    expect(timelineKey("Cancellation requested")).toBe("CancellationRequested");
    const zt = createTranslator({ locale: "zh-CN", messages: zh, namespace: "trade.ordersView.timeline" });
    for (const label of ["Ordered", "Paid", "Shipped", "Delivered", "Completed", "Cancellation requested", "Canceled"]) {
      expect(zt.has(timelineKey(label) as never)).toBe(true);
    }
    expect(zt("CancellationRequested" as never)).toBe("申请取消");
  });
});
