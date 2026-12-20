import { Image, Space, Tag, Typography } from "antd";
import { t } from "../../i18n";
import type { DimensionView, ListingView, Money } from "./selectionApi";
import { formatSiteTime } from "../../siteTime";

/*
 * 智能选品 X3 页面共用的标签与格式化（今日推荐、候选详情）。后端给的是代码与资源 key，这里只做展示映射，不做业务判定。
 */

export const OUTLOOK: Record<string, { label: string; color?: string }> = {
  STRONG: { label: t("前景强"), color: "green" },
  PROMISING: { label: t("有潜力"), color: "blue" },
  UNCERTAIN: { label: t("不确定"), color: "orange" },
  WEAK: { label: t("前景弱"), color: "red" },
};

export const AI_ACTION: Record<string, { label: string; color?: string }> = {
  LIST: { label: t("建议上架"), color: "green" },
  WATCH: { label: t("建议观察"), color: "orange" },
  SKIP: { label: t("建议跳过"), color: "default" },
};

export const DIMENSION: Record<string, string> = {
  demand: t("需求"),
  growth: t("增长"),
  profit: t("利润"),
  supply: t("供应"),
  competition: t("竞争"),
  fit: t("契合"),
};

export const LISTING_STATUS: Record<string, { label: string; color?: string }> = {
  RUNNING: { label: t("进行中"), color: "processing" },
  WAITING: { label: t("等待中"), color: "gold" },
  FAILED: { label: t("失败"), color: "red" },
  LISTED: { label: t("已上架"), color: "green" },
  ABORTED: { label: t("已终止"), color: "default" },
};

export const STEP: Record<string, string> = {
  SOURCE_APPROVE: t("货源入库"),
  ASSET_REGISTER: t("素材登记"),
  LISTING_SUBMIT: t("发品提交"),
  REVIEW: t("发品审核"),
  BIND: t("货源绑定"),
  PRICE: t("设价"),
  ON_SHELF: t("上架"),
  DONE: t("已完成"),
};

export const STEPS = ["SOURCE_APPROVE", "ASSET_REGISTER", "LISTING_SUBMIT", "REVIEW", "BIND", "PRICE", "ON_SHELF"];

export const STEP_STATUS: Record<string, { label: string; color?: string }> = {
  PENDING: { label: t("未开始"), color: "default" },
  SUCCEEDED: { label: t("已完成"), color: "green" },
  WAITING: { label: t("等待中"), color: "gold" },
  FAILED: { label: t("失败"), color: "red" },
};

export const WAITING_FOR: Record<string, string> = {
  REVIEW: t("等待发品审核"),
  PRICE_APPROVAL: t("等待价格审批"),
  STOCK: t("等待库存同步"),
};

export const ERROR_KIND: Record<string, string> = {
  RETRYABLE: t("自动重试"),
  BUSINESS: t("等人处理"),
};

export const REJECT_REASONS: { value: string; label: string }[] = [
  { value: "LOW_MARGIN", label: t("利润低") },
  { value: "HIGH_RISK", label: t("风险高") },
  { value: "OFF_POSITIONING", label: t("不符合定位") },
  { value: "SOURCE_QUALITY", label: t("货源质量") },
  { value: "OTHER", label: t("其他") },
];

export const DECISION: Record<string, string> = {
  LIST: t("通过并上架"),
  WATCH: t("观察"),
  REJECT: t("驳回"),
};

export const FILTER: Record<string, string> = {
  CATEGORY_RESTRICTED: t("类目禁售或需额外认证"),
  BRAND_IP: t("标题可能含第三方品牌或知名 IP"),
  MARGIN_BELOW_FLOOR: t("建议价下毛利率低于底线"),
  STOCK_INSUFFICIENT: t("美国仓已验证库存不足"),
  DELIVERY_TOO_SLOW: t("没有满足承诺时效的物流方式"),
  PARCEL_OVERSIZE: t("重量或尺寸超出包邮上限"),
  FEED_INCOMPLETE: t("缺标题、主图或价格"),
  SOURCE_UNAVAILABLE: t("取不到货源详情"),
};

export const NOTE: Record<string, string> = {
  "SELECTION_NOTE.NO_BRAND_DECLARE": t("无品牌：上架时按无标识申报"),
  "SELECTION_NOTE.PARCEL_UNKNOWN": t("重量或尺寸未知：上架前核对包邮上限"),
  "SELECTION_NOTE.BRAND_SCREEN_UNCHECKED": t("AI 品牌初筛未完成：请人工核对标题"),
};

/** 上架流程的失败原因（资源 key + 参数）。 */
const LISTING_ERROR: Record<string, string> = {
  SEL_LISTING_CONTENT_BLOCKED: t("上架文案命中内容红线，请修改后重试。"),
  SEL_LISTING_ASSET_UNUSABLE: t("有图片未获站内使用授权。"),
  SEL_LISTING_VALIDATION_FAILED: t("发品校验未通过，请修正后重试。"),
  SEL_LISTING_REVIEW_REJECTED: t("发品审核被驳回。"),
  SEL_LISTING_NO_WAREHOUSE: t("供应商没有登记虚拟仓。"),
  SEL_LISTING_PRICE_REJECTED: t("售价被价格护栏拦截或审批驳回。"),
  SEL_LISTING_SHELF_BLOCKED: t("商品暂不满足上架条件。"),
};

/**
 * 失败原因换成文案：步骤行为「CODE: 详情」，流程行为「STEP CODE: 详情」（ListingFlow.fail）；
 * 认得的步骤名与错误码换成中文，余下的详情原样附在后面，认不出的原样显示。
 */
/** 信号原始值的口径。 */
export const METRIC_TYPE: Record<string, string> = {
  RELATIVE_INDEX_0_100: t("相对指数（0–100）"),
  RANK: t("名次"),
  COUNT: t("计数"),
  VIEWS: t("播放量"),
  MENTIONS: t("提及次数"),
  MENTION: t("提及次数"),
  GROWTH_RATE: t("增长率"),
};

export function errorText(v?: string | null): string {
  if (!v) return "-";
  let rest = v.trim();
  let prefix = "";
  const step = /^([A-Z_]+) (?=\S)/.exec(rest);
  if (step && STEP[step[1]]) {
    prefix = `${STEP[step[1]]} · `;
    rest = rest.slice(step[0].length);
  }
  const m = /^([A-Z][A-Z0-9_]*)(.*)$/s.exec(rest);
  if (m && LISTING_ERROR[m[1]]) return `${prefix}${LISTING_ERROR[m[1]]}${m[2].replace(/^:\s*/, " ")}`;
  return `${prefix}${rest}`;
}

export const https = (u?: string | null): u is string => !!u && /^https:\/\//i.test(u);

export function money(m?: Money | null): string {
  if (!m || m.amount === null || m.amount === undefined || m.amount === "") return "-";
  const n = Number(m.amount);
  const amount = Number.isFinite(n) ? n.toFixed(2) : m.amount;
  return m.currency === "USD" ? `$${amount}` : `${m.currency} ${amount}`;
}

/** 0–1 的比例显示为百分比。 */
export function pct(r?: number | null): string {
  return r === null || r === undefined ? "-" : `${(Number(r) * 100).toFixed(1)}%`;
}

export function score(v?: number | null): string {
  return v === null || v === undefined ? "-" : Number(v).toFixed(1);
}

export const time = (v?: string | null) => (v ? formatSiteTime(v) : "-");

export function LabelTag({ map, value }: { map: Record<string, { label: string; color?: string }>; value?: string | null }) {
  if (!value) return <>-</>;
  const s = map[value];
  return <Tag color={s?.color}>{s?.label ?? value}</Tag>;
}

export function ListingStatusTag({ listing }: { listing: Pick<ListingView, "status"> }) {
  return <LabelTag map={LISTING_STATUS} value={listing.status} />;
}

/** 货源图：只放 https。 */
export function Thumb({ url, size = 48 }: { url?: string | null; size?: number }) {
  if (!https(url)) return <>-</>;
  return <Image src={url} width={size} height={size} style={{ objectFit: "cover" }} preview={false} referrerPolicy="no-referrer" alt="" />;
}

export function Dimensions({ dims }: { dims?: DimensionView[] | null }) {
  if (!dims?.length) return <Typography.Text type="secondary">-</Typography.Text>;
  return (
    <Space size={[4, 4]} wrap>
      {dims.map((d) => (
        <Tag key={d.code}>
          {DIMENSION[d.code] ?? d.code} {score(d.score)}
          {d.weight !== null && d.weight !== undefined ? ` ×${Number(d.weight)}` : ""}
        </Tag>
      ))}
    </Space>
  );
}
