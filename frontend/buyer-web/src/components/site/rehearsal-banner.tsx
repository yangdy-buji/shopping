import { useTranslations } from "next-intl";

/** 生产彩排镜像（scripts/deploy-prod.sh PROD_REHEARSAL=1 → 构建参数 SHOP_REHEARSAL → NEXT_PUBLIC_SHOP_REHEARSAL=1）；正式与 dev / staging 为 0。 */
export function rehearsalBuild(): boolean {
  return process.env.NEXT_PUBLIC_SHOP_REHEARSAL === "1";
}

/**
 * 彩排环境的“非正式环境”横幅（docs/runbook/prod-rehearsal.md）：全站每页最顶部常显、不可关闭，结算与支付页也显示，
 * 说明只接受测试支付、不会真实扣款。正式镜像不渲染任何东西。
 */
export function RehearsalBanner({ enabled = rehearsalBuild() }: { enabled?: boolean }) {
  const t = useTranslations("site.rehearsalBanner");
  if (!enabled) return null;
  return (
    <div role="alert" data-testid="rehearsal-banner" className="bg-warning-700 px-4 py-2 text-center text-sm font-semibold text-white">
      {t("notice")}
    </div>
  );
}
