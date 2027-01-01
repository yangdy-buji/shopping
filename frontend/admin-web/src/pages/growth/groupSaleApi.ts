import { type AdminComponents, newIdempotencyKey, request } from "@yuanyuan/api-client";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];

/* 视图类型按后端 GroupSaleAdminController 的 Grw* 记录手写（可空的写准），请求体用生成类型。 */
export interface GroupSaleStats {
  /** 打开次数（不去重） */
  opens: number;
  orders: number;
  /** 实付减退款 */
  sales: string;
  currency: string;
}

export interface GroupSaleSummary {
  saleId: string;
  title: string;
  endsAt: string;
  status: string;
  itemCount: number;
  stats: GroupSaleStats;
}

export interface GroupSaleItem {
  productId: string;
  title: string;
  imageUrl?: string | null;
  price?: string | null;
  priceVaries: boolean;
  available: boolean;
}

export interface GroupSaleChannel {
  channelId: string;
  code: string;
  name: string;
  stats: GroupSaleStats;
}

export interface GroupSale {
  saleId: string;
  title: string;
  messageText?: string | null;
  endsAt: string;
  status: string;
  cardImageUrl?: string | null;
  /** 生成卡片图之后商品或价格变了 */
  cardStale: boolean;
  version: number;
  publishedAt?: string | null;
  items: GroupSaleItem[];
  channels: GroupSaleChannel[];
  /** 卖家开放的配送方式：EXPRESS 快递、PICKUP 到店自提、INSTANT 同城即时配送 */
  deliveryModes: string[];
}

export type SaveGroupSaleRequest = S["GrwSaveGroupSaleRequest"];

const base = "/api/admin/v1/growth/group-sales";
const enc = encodeURIComponent;
const send = <T>(path: string, method: string, body: unknown) =>
  request<T>(path, { method, body, idempotencyKey: newIdempotencyKey() });

export const groupSaleApi = {
  list: () => request<GroupSaleSummary[]>(base),
  get: (id: string) => request<GroupSale>(`${base}/${enc(id)}`),
  create: (body: SaveGroupSaleRequest) => send<GroupSale>(base, "POST", body),
  update: (id: string, body: SaveGroupSaleRequest) => send<GroupSale>(`${base}/${enc(id)}`, "PUT", body),
  publish: (id: string, version: number) => send<GroupSale>(`${base}/${enc(id)}/publish`, "POST", { version }),
  end: (id: string, version: number) => send<GroupSale>(`${base}/${enc(id)}/end`, "POST", { version }),
  addChannel: (id: string, name: string) => send<GroupSale>(`${base}/${enc(id)}/channels`, "POST", { name }),
  qrCode: (id: string, channelId: string, envVersion: string) =>
    request<{ imageBase64: string }>(`${base}/${enc(id)}/channels/${enc(channelId)}/qr-code?envVersion=${enc(envVersion)}`),
  /** 直传对象存储，返回公开地址。 */
  uploadCard: async (file: File) => {
    const ticket = await request<{ putUrl: string; publicUrl: string; contentType: string }>(`${base}/card-uploads`, {
      method: "POST",
      body: { contentType: file.type, sizeBytes: file.size },
    });
    const res = await fetch(ticket.putUrl, { method: "PUT", headers: { "Content-Type": ticket.contentType }, body: file });
    if (!res.ok) throw new Error(t("卡片图上传失败"));
    return ticket.publicUrl;
  },
};

export const groupSaleStatus = (s: string) =>
  (({ DRAFT: t("草稿"), PUBLISHED: t("进行中"), ENDED: t("已结束") }) as Record<string, string>)[s] ?? s;
export const groupSaleStatusColor = (s: string) => (({ PUBLISHED: "green", DRAFT: "blue" }) as Record<string, string>)[s] ?? "default";

/** datetime-local 的值 ↔ ISO，按站点业务日时区（中国站为北京时间），不随运营电脑的时区变。 */
export function toLocalInput(iso: string, zone: string): string {
  return new Intl.DateTimeFormat("sv-SE", { timeZone: zone, dateStyle: "short", timeStyle: "short" }).format(new Date(iso)).replace(" ", "T");
}

export function fromLocalInput(value: string, zone: string): string {
  const asUtc = Date.parse(`${value}:00Z`);
  const shown = Date.parse(`${toLocalInput(new Date(asUtc).toISOString(), zone)}:00Z`);
  return new Date(asUtc - (shown - asUtc)).toISOString();
}
