import type { Metadata } from "next";
import { ClaimableCoupons } from "@/components/promotion/coupons";

export const metadata: Metadata = { title: "Coupons", description: "Claim coupons and save on your next order." };

/** 领券中心（买家端“领券”）：游客可浏览，领取需登录。 */
export default function CouponCenterPage() {
  return (
    <div className="mx-auto max-w-3xl space-y-6">
      <h1 className="text-2xl font-semibold">Coupon center</h1>
      <ClaimableCoupons />
    </div>
  );
}
