import { t } from "../../i18n";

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

export const time = (v?: string | null) => (v ? new Date(v).toLocaleString("zh-CN") : "-");
