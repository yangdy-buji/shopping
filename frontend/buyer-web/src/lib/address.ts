import { request, type BuyerComponents } from "@yuanyuan/api-client";

type S = BuyerComponents["schemas"];
export type GeoRegion = S["GeoRegion"];

type AddressLike = {
  receiverName?: string;
  country?: string;
  region?: string;
  city?: string;
  district?: string;
  line1?: string;
  line2?: string;
  postalCode?: string;
};

/** 行政区划（中国站 cn-#24）：parent 为空取省级；美国站返回空列表。 */
export const geoApi = {
  regions: (parent?: string) =>
    request<GeoRegion[]>(
      `/api/buyer/v1/geo/regions${parent ? `?parent=${encodeURIComponent(parent)}` : ""}`,
    ),
};

export function isChinaAddress(a?: AddressLike): boolean {
  return a?.country === "CN";
}

/**
 * 地址显示成一行（不含收货人）。中国地址按“省 市 区 详细地址”从大到小、不加逗号；省与市同名（直辖市）只写一次；
 * 美国地址按 “line1, line2, City, ST 12345”。
 */
export function formatAddress(a?: AddressLike): string {
  if (!a) return "";
  if (isChinaAddress(a)) {
    const parts = [
      a.region,
      a.city === a.region ? undefined : a.city,
      a.district,
      a.line1,
      a.line2,
    ];
    return parts.filter((x) => x && x.trim().length > 0).join(" ");
  }
  const cityLine = [a.city, [a.region, a.postalCode].filter(Boolean).join(" ")]
    .filter(Boolean)
    .join(", ");
  return [a.line1, a.line2, cityLine]
    .filter((x) => x && x.length > 0)
    .join(", ");
}

/** 带收货人的一行（订单改地址、重新投递的下拉项）。 */
export function formatAddressWithName(a?: AddressLike): string {
  if (!a) return "";
  const body = formatAddress(a);
  if (isChinaAddress(a))
    return [a.receiverName, body].filter(Boolean).join("，");
  return [a.receiverName, body].filter(Boolean).join(", ");
}
