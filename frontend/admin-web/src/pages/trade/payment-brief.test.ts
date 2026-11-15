import { describe, expect, it } from "vitest";
import { paymentBriefText } from "./OrdersPage";

/** 零元单（变更 iteration-5 #781）：服务端支付摘要 “No payment needed” 在后台显示中文，其余原样。 */
describe("paymentBriefText", () => {
  it("零元单显示无需支付（券抵扣）", () => {
    expect(paymentBriefText("No payment needed")).toBe("无需支付（券抵扣）");
    expect(paymentBriefText("Visa •••• 4242")).toBe("Visa •••• 4242");
    expect(paymentBriefText(undefined)).toBe("—");
  });
});
