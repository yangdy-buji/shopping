import { t } from "../i18n";
import { useChinaSite } from "../site";
import { BRAND } from "../theme";

/**
 * 品牌区：VS 标志 + vsmall.cc 字标 + “管理后台”。tone=dark 用于藏青侧栏（白字），light 用于浅色背景（藏青字）；
 * collapsed 时只留标志（侧栏收起）。
 */
export function BrandMark({ collapsed = false, tone = "dark" }: { collapsed?: boolean; tone?: "dark" | "light" }) {
  const wordColor = tone === "dark" ? "#FFFFFF" : BRAND.navy;
  const subColor = tone === "dark" ? BRAND.siderMuted : "#5B6478";
  // 中国站字标 vsshop.cn（cn-trial 走查 #24）；会话取不到时按美国站
  const [word, tld] = useChinaSite() ? ["vsshop", ".cn"] : ["vsmall", ".cc"];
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
