"use client";

import { useEffect, useId, useRef, useState } from "react";
import { addSearchHistory, clearSearchHistory, readSearchHistory } from "@/lib/search-history";
import { useTranslations } from "next-intl";

const API = "/api/buyer/v1/catalog/search";
const DEBOUNCE_MS = 150;

interface Suggestion {
  /** 文本（提交时作为查询词）。 */
  text: string;
  /** 分组：联想、历史、热搜。 */
  kind: "suggest" | "history" | "hot";
  categoryId?: string;
  categoryName?: string;
}

type SuggestResponse = { items?: { text?: string; targetCategoryId?: string | null; targetCategoryName?: string | null }[] };

function hrefFor(s: Suggestion): string {
  const p = new URLSearchParams({ q: s.text });
  if (s.categoryId) p.set("category", s.categoryId);
  return `/search?${p}`;
}

/**
 * 顶部搜索框：底层仍是普通 GET 表单提交到 /search（没有脚本时照常可用）；有脚本时增强为 combobox：
 * 输入时联想，聚焦且未输入时显示本地历史与热搜。上下键选择、回车进入、Esc 关闭（WAI-ARIA combobox 模式）。
 */
export function SearchBox({ defaultValue }: { defaultValue?: string }) {
  const tr = useTranslations("catalog.searchBox");
  const [value, setValue] = useState(defaultValue ?? "");
  const [open, setOpen] = useState(false);
  const [options, setOptions] = useState<Suggestion[]>([]);
  const [active, setActive] = useState(-1);
  const hot = useRef<string[] | null>(null);
  const latest = useRef(0);
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const rootRef = useRef<HTMLFormElement>(null);
  const listId = useId();

  useEffect(() => () => clearTimeout(timer.current), []);

  useEffect(() => {
    const onDown = (e: MouseEvent) => {
      if (!rootRef.current?.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener("mousedown", onDown);
    return () => document.removeEventListener("mousedown", onDown);
  }, []);

  const show = (next: Suggestion[]) => {
    setOptions(next);
    setActive(-1);
    setOpen(next.length > 0);
  };

  const showIdle = async () => {
    const request = ++latest.current;
    const history = readSearchHistory().map((text): Suggestion => ({ text, kind: "history" }));
    show(history);
    if (hot.current === null) {
      try {
        const res = await fetch(`${API}/hot`, { credentials: "omit" });
        hot.current = res.ok ? ((await res.json()) as string[]) : [];
      } catch {
        hot.current = [];
      }
    }
    if (request !== latest.current) return;
    const seen = new Set(history.map((h) => h.text.toLowerCase()));
    show([...history, ...hot.current.filter((t) => !seen.has(t.toLowerCase())).map((text): Suggestion => ({ text, kind: "hot" }))]);
  };

  const showSuggest = async (q: string) => {
    const request = ++latest.current;
    try {
      const res = await fetch(`${API}/suggest?${new URLSearchParams({ q })}`, { credentials: "omit" });
      const body = res.ok ? ((await res.json()) as SuggestResponse) : { items: [] };
      if (request !== latest.current) return; // 丢弃过期响应
      show(
        (body.items ?? [])
          .filter((i) => i.text)
          .map((i) => ({
            text: i.text as string,
            kind: "suggest" as const,
            categoryId: i.targetCategoryId ?? undefined,
            categoryName: i.targetCategoryName ?? undefined,
          })),
      );
    } catch {
      if (request === latest.current) show([]);
    }
  };

  const onChange = (next: string) => {
    setValue(next);
    clearTimeout(timer.current);
    const q = next.trim();
    if (!q) {
      void showIdle();
      return;
    }
    timer.current = setTimeout(() => void showSuggest(q), DEBOUNCE_MS);
  };

  const onKeyDown = (e: React.KeyboardEvent<HTMLInputElement>) => {
    if (e.key === "Escape") {
      setOpen(false);
      setActive(-1);
      return;
    }
    if (e.key === "ArrowDown" || e.key === "ArrowUp") {
      if (!open || options.length === 0) return;
      e.preventDefault();
      const delta = e.key === "ArrowDown" ? 1 : -1;
      // -1 表示焦点回到输入框：在 -1 … n-1 之间循环
      setActive((i) => ((i + 1 + delta + options.length + 1) % (options.length + 1)) - 1);
      return;
    }
    if (e.key === "Enter" && open && active >= 0 && active < options.length) {
      e.preventDefault();
      go(options[active]);
    }
  };

  const go = (s: Suggestion) => {
    addSearchHistory(s.text);
    setValue(s.text);
    setOpen(false);
    window.location.assign(hrefFor(s));
  };

  const activeId = open && active >= 0 && active < options.length ? `${listId}-${active}` : undefined;

  return (
    <form
      ref={rootRef}
      role="search"
      method="get"
      action="/search"
      className="relative flex w-full max-w-xl"
      onSubmit={() => addSearchHistory(value)}
    >
      <label htmlFor="site-search" className="sr-only">{tr("searchProducts")}</label>
      <input
        id="site-search"
        name="q"
        type="search"
        value={value}
        onChange={(e) => onChange(e.target.value)}
        onFocus={() => {
          if (!value.trim()) void showIdle();
        }}
        onKeyDown={onKeyDown}
        maxLength={128}
        placeholder={tr("searchProducts")}
        autoComplete="off"
        role="combobox"
        aria-expanded={open}
        aria-controls={listId}
        aria-autocomplete="list"
        aria-activedescendant={activeId}
        className="w-full rounded-l-control border border-line px-3 py-2"
      />
      <button type="submit" className="rounded-r-control bg-brand-600 px-4 font-medium text-white hover:bg-brand-700">{tr("search")}</button>
      <div hidden={!open} className="absolute left-0 right-0 top-full z-20 mt-1 rounded-control border border-line bg-white shadow-lg">
        <ul id={listId} role="listbox" aria-label={tr("searchSuggestions")} className="max-h-96 overflow-auto py-1">
          {options.map((s, i) => (
            <li
              key={`${s.kind}-${s.text}-${s.categoryId ?? ""}`}
              id={`${listId}-${i}`}
              role="option"
              aria-selected={i === active}
              // mousedown 先于输入框失焦，点击不会被关闭打断
              onMouseDown={(e) => {
                e.preventDefault();
                go(s);
              }}
              className={`flex cursor-pointer items-center justify-between gap-3 px-3 py-2 ${i === active ? "bg-surface-muted" : ""}`}
            >
              <span className="truncate">{s.text}</span>
              <span className="shrink-0 text-sm text-ink-muted">
                {s.categoryName ? `in ${s.categoryName}` : s.kind === "history" ? tr("recent") : s.kind === "hot" ? tr("popular") : ""}
              </span>
            </li>
          ))}
        </ul>
        {open && options.some((s) => s.kind === "history") && (
          <div className="border-t border-line px-3 py-1 text-right">
            <button
              type="button"
              className="text-sm underline"
              onMouseDown={(e) => e.preventDefault()}
              onClick={() => {
                clearSearchHistory();
                show(options.filter((s) => s.kind !== "history"));
              }}
            >{tr("clearRecentSearches")}</button>
          </div>
        )}
      </div>
    </form>
  );
}
