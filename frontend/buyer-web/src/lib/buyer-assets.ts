import { request, type BuyerComponents } from "@yuanyuan/api-client";
import { parseConsent } from "./consent";
import { clearLocalViews, readLocalViews } from "./recent-views";

type S = BuyerComponents["schemas"];
export type AssetCard = S["BuyerAssetCard"];
export type FavoritePage = S["FavoritePage"];
export type RecentViewList = S["RecentViewList"];
export type StockAlertPage = S["StockAlertPage"];
export type StockAlertItem = S["StockAlertItem"];
export type ProductAssetState = S["ProductAssetState"];
export type ProductCardList = S["ProductCardList"];

const BASE = "/api/buyer/v1/account";

/** 收藏、最近浏览与到货通知（买家端 #18、#4；切片 U1，变更 iteration-5 #205–#211）。 */
export const buyerAssetApi = {
  state: (productId: string, offerId?: string) =>
    request<ProductAssetState>(
      `${BASE}/product-asset-state?productId=${encodeURIComponent(productId)}${offerId ? `&offerId=${encodeURIComponent(offerId)}` : ""}`,
    ),
  favorites: (page = 1, size = 24) => request<FavoritePage>(`${BASE}/favorites?page=${page}&size=${size}`),
  addFavorite: (productId: string) => request<void>(`${BASE}/favorites/${encodeURIComponent(productId)}`, { method: "PUT" }),
  removeFavorite: (productId: string) =>
    request<void>(`${BASE}/favorites/${encodeURIComponent(productId)}`, { method: "DELETE" }),
  recentViews: (limit = 24) => request<RecentViewList>(`${BASE}/recent-views?limit=${limit}`),
  recordView: (productId: string) => request<unknown>(`${BASE}/recent-views`, { method: "POST", body: { productId } }),
  mergeViews: (items: { productId: string; viewedAt: string }[]) =>
    request<unknown>(`${BASE}/recent-views/merge`, { method: "POST", body: { items } }),
  clearViews: () => request<void>(`${BASE}/recent-views`, { method: "DELETE" }),
  stockAlerts: (page = 1, size = 24) => request<StockAlertPage>(`${BASE}/stock-alerts?page=${page}&size=${size}`),
  subscribeStockAlert: (productId: string, offerId: string) =>
    request<void>(`${BASE}/stock-alerts`, { method: "POST", body: { productId, offerId } }),
  cancelStockAlert: (offerId: string) =>
    request<void>(`${BASE}/stock-alerts/${encodeURIComponent(offerId)}`, { method: "DELETE" }),
  /** 公开：游客本地记录取卡片。 */
  productCards: (productIds: string[]) =>
    request<ProductCardList>(`/api/buyer/v1/catalog/product-cards?productIds=${productIds.map(encodeURIComponent).join(",")}`),
};

/** 买家明确拒绝了分析类同意（设计：只在未拒绝时记录；还没决定不算拒绝）。 */
export function viewsDeclined(cookieHeader: string): boolean {
  const consent = parseConsent(cookieHeader);
  return consent !== null && !consent.analytics;
}

/** 登录后把游客本地记录并入账号；成功才清空本地，失败下次再试。 */
export async function mergeLocalViews(): Promise<void> {
  const local = readLocalViews();
  if (local.length === 0) return;
  await buyerAssetApi.mergeViews(local);
  clearLocalViews();
}
