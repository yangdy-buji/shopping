import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

export const statusLabel = (s?: string) =>
  (
    ({
      DRAFT: t("草稿"),
      IN_REVIEW: t("待审核"),
      APPROVED: t("已通过"),
      SCHEDULED: t("已排期"),
      PUBLISHED: t("已发布"),
      FAILED: t("发布失败"),
      ARCHIVED: t("已归档"),
      PAUSED: t("已暂停"),
    }) as Record<string, string>
  )[s ?? ""] ?? s ?? "-";

export const statusColor = (s?: string) =>
  (
    ({ DRAFT: "default", IN_REVIEW: "orange", APPROVED: "blue", SCHEDULED: "geekblue", PUBLISHED: "green", FAILED: "red", ARCHIVED: "default", PAUSED: "gold" }) as Record<
      string,
      string
    >
  )[s ?? ""] ?? "default";

export const platformLabel = (p?: string) =>
  ({ PINTEREST: "Pinterest", INSTAGRAM: "Instagram", FACEBOOK: "Facebook", TIKTOK: "TikTok", X: "X" })[p ?? ""] ?? p ?? "-";

export const aiLabel = (s?: string) =>
  (
    ({
      OK: t("AI 已生成"),
      FALLBACK: t("AI 输出不可用，已给空白模板"),
      UNAVAILABLE: t("AI 未开启或不可用，已给空白模板"),
      NONE: t("未用 AI"),
    }) as Record<string, string>
  )[s ?? ""] ?? s ?? "-";

export const time = (v?: string | null) => (v ? formatSiteTime(v) : "-");

/** 变体发布状态（G3）。 */
export const publishStatusLabel = (s?: string | null) =>
  (
    ({
      NONE: t("未排期"),
      QUEUED: t("排队中"),
      PUBLISHING: t("平台处理中"),
      PUBLISHED: t("已发布"),
      FAILED: t("发布失败"),
      MANUAL_DUE: t("待人工发布"),
      PAUSED: t("已暂停"),
    }) as Record<string, string>
  )[s ?? ""] ?? s ?? "-";

/** 账号授权状态（G3）。 */
export const linkStatusLabel = (s?: string | null) =>
  (
    ({
      NONE: t("未授权"),
      LINKED: t("已授权"),
      NEEDS_REAUTH: t("需重新授权"),
      UNLINKED: t("已断开"),
    }) as Record<string, string>
  )[s ?? ""] ?? s ?? "-";

export const linkStatusColor = (s?: string | null) =>
  (({ LINKED: "green", NEEDS_REAUTH: "orange", UNLINKED: "red" }) as Record<string, string>)[s ?? ""] ?? "default";

/** 暂停原因（G4）：OFF_SHELF / BANNED / OUT_OF_STOCK:<商品 id>。 */
export const pauseReasonLabel = (s?: string | null) => {
  if (!s) return "-";
  const [kind, productId] = s.split(":");
  const what = ({ OFF_SHELF: t("商品下架"), BANNED: t("商品被禁售"), OUT_OF_STOCK: t("商品无货") } as Record<string, string>)[kind] ?? kind;
  return productId ? `${what}（${t("商品")} ${productId}）` : what;
};
