/**
 * VS Mall 标志（设计规范“标志”：VS 圆角方块，海浪线 = Voyage，珊瑚色太阳 = Seek）。装饰性，名称由外层链接的 aria-label 承载。
 * 字标（美国站缺省 vsgoods.com）是品牌名（专有名词，不进文案资源）。
 */
export function BrandMark({ size = 40 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 40 40" aria-hidden="true" focusable="false" className="flex-none">
      <rect width="40" height="40" rx="12" fill="#0B7A73" />
      <circle cx="31" cy="9" r="4" fill="#FF6B57" />
      <path d="M6 27c5-4 9-4 14 0s9 4 14 0" fill="none" stroke="#FFFFFF" strokeWidth="2.2" strokeLinecap="round" opacity="0.55" />
      <text x="20" y="24" textAnchor="middle" fontWeight="800" fontSize="15" fill="#FFFFFF" style={{ fontFamily: "var(--font-display)" }}>
        VS
      </text>
    </svg>
  );
}

/** 美国站字标缺省值：站点设置没配 sys_config site.brand.wordmark 时显示（2026-12-17 用户注册 vsgoods.com 作为美国站 To C 域名）。 */
export const DEFAULT_WORDMARK = "vsgoods.com";

/**
 * 字标（缺省 “vsgoods.com”）：奶油底上最后一个点之后的部分（如 .com）用珊瑚色，青绿底（页脚）上用阳光黄。
 * 画成 SVG：标志文字不受文字对比度要求约束（WCAG 1.4.3 例外），珊瑚后缀在奶油底只有 2.7:1，做成 HTML 文字会被
 * axe / Lighthouse 的 color-contrast 判为违规；SVG 文字不在其检查范围。textLength 固定字宽，字体未加载时也不变形。
 * label 给出时作为图片名称（页脚）；在已有名称的链接里（页头）不传，整体对读屏器隐藏。
 */
export function Wordmark({ onBrand = false, size = 24, label, text }: { onBrand?: boolean; size?: number; label?: string; text?: string }) {
  // 站点字标（sys_config site.brand.wordmark，C5-2b）：最后一个点之后的部分着强调色；未配置时为内置 DEFAULT_WORDMARK
  const word = text || DEFAULT_WORDMARK;
  const dot = word.lastIndexOf(".");
  const head = dot > 0 ? word.slice(0, dot) : word;
  const tail = dot > 0 ? word.slice(dot) : "";
  const width = Math.round(size * 4.9);
  const height = Math.round(size * 1.25);
  return (
    <svg
      width={width}
      height={height}
      viewBox="0 0 118 30"
      className="flex-none"
      focusable="false"
      {...(label ? { role: "img", "aria-label": label } : { "aria-hidden": true })}
    >
      <text
        x="0"
        y="23"
        textLength="116"
        lengthAdjust="spacingAndGlyphs"
        fontSize="24"
        fontWeight="800"
        letterSpacing="-0.5"
        fill={onBrand ? "#FFFFFF" : "#3A2A22"}
        style={{ fontFamily: "var(--font-display)" }}
      >
        {head}
        {tail && <tspan fill={onBrand ? "#FFD166" : "#FF6B57"}>{tail}</tspan>}
      </text>
    </svg>
  );
}
