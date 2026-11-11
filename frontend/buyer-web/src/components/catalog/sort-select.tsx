"use client";

import { useSyncExternalStore } from "react";

const subscribeNever = () => () => undefined;

/**
 * 排序下拉（列表顶部筛选条）：有脚本时改选即提交所在的 GET 表单；没有脚本时显示“Apply”按钮（服务端渲染的表单照常可用）。
 * 文案由服务端组件传入（本组件不取命名空间）。
 */
export function SortSelect({
  id,
  name,
  defaultValue,
  options,
  applyLabel,
}: {
  id: string;
  name: string;
  defaultValue: string;
  options: { value: string; label: string }[];
  applyLabel: string;
}) {
  // 服务端渲染与水合前为 false：按钮先显示，水合后隐藏（不在 effect 里 setState）
  const hydrated = useSyncExternalStore(subscribeNever, () => true, () => false);
  return (
    <>
      <select
        id={id}
        name={name}
        defaultValue={defaultValue}
        onChange={(e) => e.currentTarget.form?.requestSubmit()}
        className="h-11 rounded-full border border-line bg-surface px-4 text-sm text-ink"
      >
        {options.map((o) => (
          <option key={o.value} value={o.value}>
            {o.label}
          </option>
        ))}
      </select>
      {!hydrated && (
        <button type="submit" className="h-11 rounded-full border-[1.5px] border-brand-600 bg-surface px-4 text-sm font-bold text-brand-600 hover:bg-brand-50">
          {applyLabel}
        </button>
      )}
    </>
  );
}
