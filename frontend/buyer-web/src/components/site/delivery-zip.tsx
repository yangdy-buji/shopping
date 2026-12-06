"use client";

import { useState, useSyncExternalStore } from "react";
import { useTranslations } from "next-intl";

const ZIP_KEY = "shop.deliveryZip";

function readZip(): string {
  try {
    return window.localStorage.getItem(ZIP_KEY) ?? "";
  } catch {
    return "";
  }
}

const subscribeNever = () => () => undefined;

/**
 * 桌面顶栏的配送邮编（买家端“全局规范”；变更 iteration-5 #334）：与商品页预计送达共用同一个本地存储键，只存在本浏览器。
 * 手机顶栏不显示（商品页有输入框）。
 */
export function DeliveryZip() {
  const t = useTranslations("site.deliveryZip");
  // 服务端渲染为空，水合后读本地存储（不在 effect 里 setState）
  const stored = useSyncExternalStore(subscribeNever, readZip, () => "");
  const [saved, setSaved] = useState<string>();
  const zip = saved ?? stored;
  const [editing, setEditing] = useState(false);
  const [draft, setDraft] = useState("");

  function save() {
    if (!/^\d{5}$/.test(draft)) return;
    try {
      window.localStorage.setItem(ZIP_KEY, draft);
    } catch {
      // 隐私模式等：只在本次页面生效
    }
    setSaved(draft);
    setEditing(false);
  }

  if (editing) {
    return (
      <span className="hidden items-center gap-2 lg:flex">
        <input
          aria-label={t("deliveryZIPCode")}
          inputMode="numeric"
          maxLength={5}
          value={draft}
          onChange={(e) => setDraft(e.target.value.replace(/\D/g, ""))}
          onKeyDown={(e) => e.key === "Enter" && save()}
          className="vs-field w-24 text-sm"
        />
        <button type="button" onClick={save} className="text-sm text-ink underline">{t("save")}</button>
      </span>
    );
  }
  return (
    <button
      type="button"
      onClick={() => {
        setDraft(zip);
        setEditing(true);
      }}
      className="hidden min-h-11 items-center gap-1.5 rounded-full px-3 text-sm font-medium text-ink hover:bg-surface hover:text-brand-700 lg:inline-flex"
    >
      <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinejoin="round" aria-hidden="true" focusable="false">
        <path d="M12 21s-6.5-5.6-6.5-11a6.5 6.5 0 0 1 13 0c0 5.4-6.5 11-6.5 11z" />
        <circle cx="12" cy="10" r="2.4" />
      </svg>
      {zip ? t("deliverTo", { zip }) : t("setDeliveryZIP")}
    </button>
  );
}
