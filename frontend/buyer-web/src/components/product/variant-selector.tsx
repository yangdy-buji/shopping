import clsx from "clsx";
import Link from "next/link";
import type { VariantGroup } from "@/lib/product";

/**
 * 变体选择（每个维度一组）：选项是普通链接 ?v={productId}，可分享、可抓取；App Router 软导航，不整页刷新。
 * 当前选中项不是链接（aria-current），无在售的取值标注 “unavailable”。
 */
export function VariantSelector({ groups }: { groups: VariantGroup[] }) {
  if (groups.length === 0) return null;
  return (
    <div className="space-y-4">
      {groups.map((g) => {
        const selected = g.choices.find((c) => c.selected);
        return (
          <fieldset key={g.attrId} className="space-y-2">
            <legend className="text-sm font-medium">
              {g.name}
              {selected && <span className="ml-1 font-normal text-ink-muted">: {selected.value}</span>}
            </legend>
            <ul className="flex flex-wrap gap-2">
              {g.choices.map((c) => {
                const cls = clsx(
                  "inline-flex min-h-11 min-w-11 items-center rounded-[var(--radius-control)] border px-3 text-sm",
                  c.selected ? "border-brand-600 font-semibold ring-1 ring-brand-600" : "border-line hover:bg-surface-muted",
                  !c.available && !c.selected && "text-ink-muted line-through",
                );
                const text = c.available ? c.value : `${c.value} (unavailable)`;
                return (
                  <li key={c.value}>
                    {c.href ? (
                      <Link href={c.href} scroll={false} prefetch={false} className={cls}>
                        {text}
                      </Link>
                    ) : (
                      <span aria-current={c.selected ? "true" : undefined} className={cls}>
                        {text}
                      </span>
                    )}
                  </li>
                );
              })}
            </ul>
          </fieldset>
        );
      })}
    </div>
  );
}
