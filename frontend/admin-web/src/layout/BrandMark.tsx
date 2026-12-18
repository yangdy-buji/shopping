import { useEffect } from "react";
import { t } from "../i18n";
import { useAuthConfig } from "../session";
import { useChinaSite } from "../site";
import { BRAND } from "../theme";

/**
 * 品牌区：VS 标志 + 站点字标（如 vsgoods.com，取 /auth/config 的站点品牌）+ “管理后台”，并把标签页标题设为“品牌名 · 管理后台”
 * （后台验收 2026-12-18 D1：原来写死 vsmall.cc / VS Mall）。tone=dark 用于藏青侧栏（白字），light 用于浅色背景（藏青字）；
 * collapsed 时只留标志（侧栏收起）。
 */
export function BrandMark({ collapsed = false, tone = "dark" }: { collapsed?: boolean; tone?: "dark" | "light" }) {
  const wordColor = tone === "dark" ? "#FFFFFF" : BRAND.navy;
  const subColor = tone === "dark" ? BRAND.siderMuted : "#5B6478";
  const config = useAuthConfig().data;
  // 取不到站点品牌时：中国站 vsshop.cn（cn-trial 走查 #24），否则美国站 vsgoods.com
  const china = useChinaSite();
  const wordmark = config?.brandWordmark || (china ? "vsshop.cn" : "vsgoods.com");
  const brandName = config?.brandName || (china ? "VS Mall" : "VS Goods");
  const dot = wordmark.lastIndexOf(".");
  const [word, tld] = dot > 0 ? [wordmark.slice(0, dot), wordmark.slice(dot)] : [wordmark, ""];
  useEffect(() => {
    document.title = `${brandName} · ${t("管理后台")}`;
  }, [brandName]);
  return (
    <div
      style={{
        display: "flex",
        alignItems: "center",
        gap: 10,
        padding: collapsed ? "20px 0" : "20px 20px 16px",
        justifyContent: collapsed ? "center" : "flex-start",
      }}
    >
      <svg width="32" height="32" viewBox="0 0 40 40" aria-hidden="true" focusable="false">
        <rect width="40" height="40" rx="12" fill={BRAND.teal} />
        <circle cx="31" cy="9" r="4" fill={BRAND.coral} />
        <text x="20" y="25" textAnchor="middle" fontWeight="800" fontSize="15" fill="#FFFFFF">
          VS
        </text>
      </svg>
      {!collapsed && (
        <span style={{ display: "flex", flexDirection: "column", lineHeight: 1.2 }}>
          <span style={{ fontWeight: 800, fontSize: 17, color: wordColor }}>
            {word}<span style={{ color: BRAND.coral }}>{tld}</span>
          </span>
          <span style={{ fontSize: 12, color: subColor }}>{t("管理后台")}</span>
        </span>
      )}
    </div>
  );
}
