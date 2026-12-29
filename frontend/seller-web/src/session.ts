import { useQuery } from "@tanstack/react-query";
import { sellerApi, type Money } from "./api";
import { businessZoneOf, setCurrentBusinessZone } from "./siteTime";

export const PERM = {
  PROFILE: "seller:profile",
  STAFF: "seller:staff",
  PRODUCT: "seller:product",
  ORDER_READ: "seller:order:read",
  ORDER_SHIP: "seller:order:ship",
  AFTERSALE: "seller:aftersale",
  SETTLEMENT: "seller:settlement",
} as const;

/** 当前登录的员工与商家；未登录 401。取到后记下站点时区，供 formatSiteTime 用。 */
export function useSession() {
  return useQuery({
    meta: { silentError: true },
    queryKey: ["session"],
    queryFn: async () => {
      const session = await sellerApi.session();
      setCurrentBusinessZone(businessZoneOf(session));
      return session;
    },
    staleTime: 60_000,
  });
}

export function useCan(permission: string): boolean {
  return useSession().data?.permissions?.includes(permission) ?? false;
}

export function useChinaSite(): boolean {
  return useSession().data?.siteCountry === "CN";
}

export function useCurrency(): string {
  return useChinaSite() ? "CNY" : "USD";
}

/** 表单里填的金额 → 金额对象；没填为空。 */
export function toMoney(amount: string | null | undefined, currency: string): Money | undefined {
  return amount ? { amount, currency } : undefined;
}
