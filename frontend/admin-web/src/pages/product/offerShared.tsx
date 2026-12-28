import { errorMessage } from "@yuanyuan/api-client";
import { App } from "antd";
import { t } from "../../i18n";

/** 商品管理页共用的状态字典与错误提示（从 OffersPage 拆出）。 */
export const OFFER_STATUS: Record<string, { color?: string; label: string }> = {
  DRAFT: { label: t("草稿") },
  ON_SHELF: { color: "green", label: t("在售") },
  OFF_SHELF: { color: "default", label: t("已下架") },
  BANNED: { color: "red", label: t("已封禁") },
};

export const REVIEW_STATUS: Record<string, { color?: string; label: string }> = {
  PENDING: { color: "orange", label: t("待审核") },
  APPROVED: { color: "green", label: t("已通过") },
  REJECTED: { color: "red", label: t("已驳回") },
};

export function useFail() {
  const { message } = App.useApp();
  return (e: unknown) => void message.error(errorMessage(e, t("操作失败")));
}

/** 生鲜的质量问题申请时限缺省值（小时，cn-#145）；只作表单预填，每个类目、商品可改。 */
export const DEFAULT_QUALITY_HOURS = 48;
