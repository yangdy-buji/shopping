import { useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Tag } from "antd";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

/** 搜索运营页共用的字典、格式化与保存钩子（从 SearchOpsPage 拆出）。 */
/**
 * 搜索运营（管理后台 #4）：同义词、搜索词干预、热搜词、联想词干预、零结果报表与运行状态。
 * 保存后的生效时间写在每个页签上：干预规则最迟 1 分钟，联想词最迟 5 分钟，同义词要重建索引（几分钟）。
 */
export const ACTIONS = [
  { value: "PIN", label: t("置顶") },
  { value: "BLOCK", label: t("屏蔽") },
  { value: "REDIRECT", label: t("跳转") },
  { value: "BOOST", label: t("提权") },
  { value: "BURY", label: t("降权") },
];
export const ACTION_LABEL = Object.fromEntries(ACTIONS.map((a) => [a.value, a.label]));
export const BOOST_FIELDS = [
  { value: "brand_id", label: t("品牌 ID") },
  { value: "category_ids", label: t("后台类目 ID") },
  { value: "tags", label: t("活动标签") },
  { value: "family_id", label: t("款 ID") },
  { value: "product_id", label: t("产品 ID") },
];

export function statusTag(status?: string) {
  return status === "ACTIVE" ? <Tag color="green">{t("启用")}</Tag> : <Tag>{t("已下线")}</Tag>;
}

export function nextStatus(status?: string) {
  return status === "ACTIVE" ? "OFFLINE" : "ACTIVE";
}

export function fmt(iso?: string | null) {
  return iso ? formatSiteTime(iso) : "—";
}

/** 本地日期 yyyy-MM-dd（报表按业务日查询，输入框用原生 date）。 */
export function dateInput(d: Date): string {
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

/** datetime-local 的值 → ISO；空为 undefined（不限时）。 */
export function windowIso(local?: string): string | undefined {
  return local ? new Date(local).toISOString() : undefined;
}

/** 表单里的 "1, 2" → ["1","2"]。 */
export function parseIds(raw?: string): string[] | undefined {
  const ids = (raw ?? "")
    .split(/[\s,，]+/)
    .map((s) => s.trim())
    .filter(Boolean);
  return ids.length ? ids : undefined;
}

/** 列表 + 抽屉表单的共用保存逻辑。 */
export function useSave(queryKey: string) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  return async (save: () => Promise<unknown>, ok = t("已保存")) => {
    try {
      await save();
      message.success(ok);
      await qc.invalidateQueries({ queryKey: [queryKey] });
      return true;
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
      return false;
    }
  };
}
