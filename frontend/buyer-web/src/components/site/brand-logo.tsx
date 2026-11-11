import clsx from "clsx";

/**
 * VS Mall 标志（设计规范“标志”：VS 圆角方块，海浪线 = Voyage，珊瑚色太阳 = Seek）。装饰性，名称由外层链接的 aria-label 承载。
 * 字标 vsmall.cc 是品牌名（专有名词，不进文案资源）。
 */
export function BrandMark({ size = 40 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 40 40" aria-hidden="true" focusable="false" className="flex-none">
      <rect width="40" height="40" rx="12" fill="#0B7A73" />
      <circle cx="31" cy="9" r="4" fill="#FF6B57" />
      <path d="M6 27c5-4 9-4 14 0s9 4 14 0" fill="none" stroke="#FFFFFF" strokeWidth="2.2" strokeLinecap="round" opacity="0.55" />
      <text x="20" y="24" textAnchor="middle" fontFamily="var(--font-display)" fontWeight="800" fontSize="15" fill="#FFFFFF">
        VS
      </text>
    </svg>
  );
}

/** 字标 “vsmall.cc”：奶油底上 .cc 用珊瑚色，青绿底（页脚）上用阳光黄。 */
export function Wordmark({ onBrand = false, className }: { onBrand?: boolean; className?: string }) {
  return (
    <span className={clsx("font-display font-extrabold tracking-tight", onBrand ? "text-white" : "text-ink", className)}>
      vsmall<span className={onBrand ? "text-highlight" : "text-accent"}>.cc</span>
    </span>
  );
}
