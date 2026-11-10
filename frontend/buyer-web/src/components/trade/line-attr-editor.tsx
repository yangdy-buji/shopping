"use client";

import { useState } from "react";
import { Button } from "@/components/ui/button";
import { useTranslations } from "next-intl";

export type AttrChoice = {
  code?: string;
  label?: string;
  required?: boolean;
  values?: { value?: string; label?: string }[];
};

/** 买家可选属性的下拉框（商品页与购物车 / 结算行内共用）。 */
export function AttrSelects({
  choices,
  values,
  onChange,
  labelPrefix = "",
}: {
  choices: AttrChoice[];
  values: Record<string, string>;
  onChange: (next: Record<string, string>) => void;
  /** 一页多行时区分读屏名称。 */
  labelPrefix?: string;
}) {
  const t = useTranslations("trade.lineAttrEditor");
  return (
    <>
      {choices.map((c) => (
        <label key={c.code} className="flex flex-wrap items-center gap-2 text-sm">
          <span>{c.label}</span>
          <select
            className="max-w-full rounded border border-line px-2 py-1"
            aria-label={`${labelPrefix}${c.label}`}
            value={values[c.code ?? ""] ?? ""}
            onChange={(e) => {
              const code = c.code ?? "";
              const next = { ...values };
              if (e.target.value) {
                next[code] = e.target.value;
              } else {
                delete next[code];
              }
              onChange(next);
            }}
          >
            <option value="">{c.required ? t("select") : t("noPreference")}</option>
            {(c.values ?? []).map((v) => (
              <option key={v.value} value={v.value}>
                {v.label}
              </option>
            ))}
          </select>
        </label>
      ))}
    </>
  );
}

/**
 * 购物车与结算行内的属性编辑器（变更 iteration-5 #410）。有待处理属性（必选没选、已选的值不再可选）时展开并提示，否则收起成“Edit options”。
 * 保存时只提交仍然可选的值，所以失效的值也能靠这里清掉（包括运营把整个属性撤下、下拉框已经没有的情况）。
 */
export function LineAttrEditor({
  title,
  options = [],
  values = {},
  unresolved = [],
  onSave,
}: {
  title?: string;
  options?: AttrChoice[];
  values?: Record<string, string>;
  unresolved?: string[];
  onSave: (extAttrs: Record<string, string>) => unknown;
}) {
  const t = useTranslations("trade.lineAttrEditor");
  const needsAttention = unresolved.length > 0;
  const [open, setOpen] = useState(false);
  const [draft, setDraft] = useState<Record<string, string>>(() => stillOffered(values, options));
  const incomplete = options.some((c) => c.required && !draft[c.code ?? ""]);
  if (!needsAttention && !open) {
    if (options.length === 0) return null;
    return (
      <button type="button" className="text-sm text-brand-600 underline" onClick={() => setOpen(true)}>{t("editOptions")}</button>
    );
  }
  return (
    <div className="space-y-2 rounded border border-line p-2" role="group" aria-label={t("optionsFor", { title: title ?? t("thisItem") })}>
      {needsAttention && (
        <p role="alert" className="text-sm font-medium text-danger-600">{t("pleaseSelectOptions")}</p>
      )}
      <AttrSelects choices={options} values={draft} onChange={setDraft} labelPrefix={t("labelPrefix", { title: title ?? t("item") })} />
      <div className="flex items-center gap-2">
        <Button
          variant="secondary"
          disabled={incomplete}
          onClick={async () => {
            await onSave(draft);
            setOpen(false);
          }}
        >{t("saveOptions")}</Button>
        {!needsAttention && (
          <Button variant="ghost" onClick={() => setOpen(false)}>{t("cancel")}</Button>
        )}
      </div>
    </div>
  );
}

/** 只留仍然可选的值：下拉框显示不了失效的值，保存时也不能带上（后端会拒绝）。 */
function stillOffered(values: Record<string, string>, options: AttrChoice[]) {
  const out: Record<string, string> = {};
  for (const c of options) {
    const v = values[c.code ?? ""];
    if (v && (c.values ?? []).some((x) => x.value === v)) out[c.code ?? ""] = v;
  }
  return out;
}
