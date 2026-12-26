import { type AdminComponents, request } from "@yuanyuan/api-client";
import { type CategoryItem } from "../../api";
import { t as tr } from "../../i18n";

/** 标签与扩展属性页共用的类型、字典与工具（从 TagsPage 拆出，iteration-5 #904）。 */
export type S = AdminComponents["schemas"];
export type TagDefinition = S["TagDefinitionItem"];
export type EntityTag = S["EntityTagItem"];
export type TagRule = S["TagRuleItem"];

export const base = "/api/admin/v1/tags";
export const post = <T,>(path: string, body?: unknown) => request<T>(`${base}${path}`, { method: "POST", body: body ?? {} });

export const STATUS: Record<string, { label: string; color: string }> = {
  DRAFT: { label: tr("草稿"), color: "default" },
  ACTIVE: { label: tr("启用"), color: "green" },
  DEPRECATED: { label: tr("已废弃（存量生效）"), color: "orange" },
  RETIRED: { label: tr("已退役"), color: "red" },
};
/** 实例标签的来源与状态（entity_tag / order_tag，变更 iteration-5 #758）。 */
export const TAG_SOURCE: Record<string, string> = { OPS: tr("运营"), SELLER: tr("商家"), SYSTEM: tr("系统"), RULE: tr("规则打标") };
export const TAG_STATUS: Record<string, string> = { ACTIVE: tr("生效中"), REVOKED: tr("已撤标") };
export const CAPABILITY: Record<string, string> = {
  SEARCHABLE: tr("不可搜索"),
  CARTABLE: tr("不可加购"),
  BUYABLE: tr("不可售"),
  SHOW_PRICE: tr("隐藏价格"),
};
export const TARGETS = ["PRODUCT", "OFFER", "USER", "CART", "CART_ITEM", "PARENT_ORDER", "ORDER", "ORDER_ITEM"];
export const PROPAGATE = ["OFFER", "CART", "CART_ITEM", "ORDER_ITEM", "PARENT_ORDER", "ORDER", "FULFILLMENT", "AFTERSALE"];
export const ENTITY_TYPES = ["PRODUCT", "OFFER", "USER", "PARENT_ORDER", "ORDER", "ORDER_ITEM"];
/** 内部枚举的中文名（页面内字典，未登记的原样显示）。 */
export const ENTITY: Record<string, string> = {
  PRODUCT: tr("产品"),
  OFFER: tr("商品"),
  USER: tr("会员"),
  CART: tr("购物车"),
  CART_ITEM: tr("购物车行"),
  PARENT_ORDER: tr("父订单"),
  ORDER: tr("订单"),
  ORDER_ITEM: tr("订单行"),
  FULFILLMENT: tr("履约"),
  AFTERSALE: tr("售后"),
};
export const KIND: Record<string, string> = { TAG: tr("标签"), ATTRIBUTE: tr("属性") };
export const VALUE_TYPE: Record<string, string> = { BOOL: tr("是否"), ENUM: tr("枚举"), STRING: tr("文本"), NUMBER: tr("数字"), JSON: tr("结构化（JSON）") };
export const WRITER: Record<string, string> = { OPS: tr("运营"), SYSTEM: tr("系统"), BUYER: tr("买家") };
export const COMPLIANCE: Record<string, string> = {
  HAZMAT: tr("危险品"),
  LITHIUM_BATTERY: tr("锂电池"),
  PROP65: tr("加州 65 号提案"),
  CHILDREN: tr("儿童产品"),
};
export const options = (values: string[], dict: Record<string, string> = {}) => values.map((value) => ({ value, label: dict[value] ?? value }));
export const names = (values: string[] | undefined, dict: Record<string, string>, sep = "、") => (values ?? []).map((v) => dict[v] ?? v).join(sep);
/** 列表页统一：sticky 表头、视口内滚动（变更 iteration-5 #797）。 */
export const listScroll = (offset: number, x?: number) => ({ x, y: `calc(100vh - ${offset}px)` });
export type CatNode = { value: string; title: string; children?: CatNode[] };
export const catTree = (nodes: CategoryItem[] = []): CatNode[] =>
  nodes.map((n) => ({ value: n.categoryId!, title: n.name ?? n.categoryId!, children: n.children?.length ? catTree(n.children) : undefined }));
export const catNames = (nodes: CategoryItem[] = [], out: Record<string, string> = {}) => {
  for (const n of nodes) {
    out[n.categoryId!] = n.name ?? n.categoryId!;
    catNames(n.children, out);
  }
  return out;
};
export const capsText = (caps?: Record<string, boolean> | null) =>
  Object.keys(caps ?? {})
    .map((k) => CAPABILITY[k] ?? k)
    .join("、") || "—";

export type DefineForm = {
  code: string;
  kind: string;
  valueType: string;
  enumValues?: { value?: string; label?: string }[];
  targets: string[];
  writableBy: string[];
  propagate?: string[];
  capabilities?: string[];
  buyerVisible?: boolean;
  requiredOnPurchase?: boolean;
  maxLength?: string;
  /** 受众：只有带这个会员标的用户能看、能买带本标签的商品 */
  audienceTag?: string;
};

/** 表单 → 请求：枚举逐行填写值与展示名（展示名为空用值）；能力只能声明拒绝。 */
export function toDefineRequest(v: DefineForm) {
  return {
    code: v.code.trim(),
    kind: v.kind,
    valueType: v.valueType,
    enumValues:
      v.valueType === "ENUM"
        ? (v.enumValues ?? [])
            .map((e) => ({ value: (e.value ?? "").trim(), label: (e.label ?? "").trim() }))
            .filter((e) => e.value)
            .map((e) => ({ value: e.value, label: e.label || e.value }))
        : [],
    targets: v.targets,
    writableBy: v.writableBy,
    propagate: v.propagate ?? [],
    capabilities: Object.fromEntries((v.capabilities ?? []).map((c) => [c, false])),
    buyerVisible: !!v.buyerVisible,
    sellerVisible: true,
    requiredOnPurchase: !!v.requiredOnPurchase,
    maxLength: v.maxLength ? Number(v.maxLength) : undefined,
    audienceTag: v.audienceTag || undefined,
  };
}
