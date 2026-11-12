import clsx from "clsx";
import Link from "next/link";
import type { VariantGroup } from "@/lib/product";
import { useTranslations } from "next-intl";

/**
 * 变体选择（每个维度一组）：选项是普通链接 ?v={productId}，可分享、可抓取；App Router 软导航，不整页刷新。
 * 当前选中项不是链接（aria-current），无在售的取值标注 “unavailable”；在售但缺货（与加购同一判定）的标注 “Out of stock”，
 * 仍可点进去看（主流做法，UAT E26，变更 iteration-5 #738）。
 */
export function VariantSelector({ groups }: { groups: VariantGroup[] }) {
  const t = useTranslations("product.variantSelector");
  if (groups.length === 0) return null;
  return (
    <div className="space-y-4">
      {groups.map((g) => {
        const selected = g.choices.find((c) => c.selected);
        return (
          <fieldset key={g.attrId} className="space-y-2.5">
            <legend className="mb-2.5 text-[15px] font-bold">
              {g.name}
              {selected && <span className="ml-1 font-medium">: {selected.value}</span>}
            </legend>
            <ul className="flex flex-wrap gap-2">
              {g.choices.map((c) => {
                // 规格按钮（VS Mall 设计规范）：48 高、圆角 12；选中青绿描边 + 薄荷底；无货虚线框、删除线
                const cls = clsx(
                  "inline-flex min-h-12 min-w-14 items-center justify-center rounded-[var(--radius-control)] px-4 text-[15px]",
                  c.selected
                    ? "border-2 border-brand-600 bg-brand-50 font-bold text-brand-700"
                    : c.available && !c.outOfStock
                      ? "border border-line bg-surface font-semibold text-ink hover:border-brand-600"
                      : "border border-dashed border-line-strong bg-surface-muted font-medium text-ink-muted line-through",
                );
                const text = !c.available ? t("unavailable", { value: c.value }) : c.outOfStock ? t("outOfStock", { value: c.value }) : c.value;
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
