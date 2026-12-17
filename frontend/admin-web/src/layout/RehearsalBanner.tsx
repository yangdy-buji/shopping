import { Alert } from "antd";
import { t } from "../i18n";

/** 生产彩排镜像（scripts/deploy-prod.sh PROD_REHEARSAL=1 → 构建参数 SHOP_REHEARSAL → VITE_SHOP_REHEARSAL=1）。正式与 dev / staging 镜像为 0。 */
export const REHEARSAL = import.meta.env.VITE_SHOP_REHEARSAL === "1";

/** 彩排环境的“非正式环境”横幅：登录页与后台每页顶部常显、不可关闭（docs/runbook/prod-rehearsal.md）。 */
export function RehearsalBanner({ enabled = REHEARSAL }: { enabled?: boolean }) {
  if (!enabled) return null;
  return (
    <Alert
      type="warning"
      banner
      showIcon
      role="alert"
      data-testid="rehearsal-banner"
      message={t("非正式环境（生产彩排）：只接测试支付，不会真实收款；彩排数据在切正式前清空。")}
    />
  );
}
