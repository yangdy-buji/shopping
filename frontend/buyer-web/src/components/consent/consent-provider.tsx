"use client";

import { clearLocalViews } from "@/lib/recent-views";
import Link from "next/link";
import { createContext, useCallback, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode, type RefObject } from "react";
import { discardQueued, setAnalyticsAllowed } from "@/lib/analytics";
import {
  clearAnalyticsCookies,
  decide,
  detectGpc,
  effectiveConsent,
  pendingVisitorId,
  readBrowserConsent,
  setConsentTextVersion,
  syncConsent,
  syncGpc,
  writeBrowserConsent,
  type ConsentState,
} from "@/lib/consent";
import type { ConsentBannerConfig } from "@/lib/site";
import { collectionNoticeHref } from "@/lib/legal";
import { useSiteCountry } from "@/components/site/site-params";
import { useTranslations } from "next-intl";

/**
 * Cookie 同意层（厂商中立，用户决定 #5）：首次访问横幅 + 偏好中心，GPC 自动视为退出出售 / 共享并显示已识别，
 * 同意存一方 Cookie、可随时撤回（页脚 “Cookie settings”）。横幅只在挂载后渲染（避免水合不一致），固定在底部、不推动页面布局（CLS）。
 */
export interface ConsentContextValue {
  /** 挂载前为 false：此时一律按未同意处理。 */
  ready: boolean;
  state: ConsentState | null;
  /** 正在问 Cookie 选择（含挂载前）：横幅占着屏幕底部，其他底部提示要让开。 */
  asking: boolean;
  gpc: boolean;
  analytics: boolean;
  advertising: boolean;
  save: (choice: { analytics: boolean; advertising: boolean }, source?: "BANNER" | "FORM") => void;
  openPreferences: () => void;
}

const ConsentContext = createContext<ConsentContextValue | null>(null);

/** 同意层之外（如单独渲染的组件）一律按“未就绪、未同意”处理。 */
const NO_CONSENT: ConsentContextValue = {
  ready: false,
  state: null,
  asking: false,
  gpc: false,
  analytics: false,
  advertising: false,
  save: () => undefined,
  openPreferences: () => undefined,
};

export function useConsent(): ConsentContextValue {
  return useContext(ConsentContext) ?? NO_CONSENT;
}

export function ConsentProvider({
  children,
  legalPages,
  config,
}: {
  children: ReactNode;
  legalPages: boolean;
  config?: ConsentBannerConfig;
}) {
  // 先定版本再读 Cookie：版本不同的旧选择视为没做过选择（重新询问）
  setConsentTextVersion(config?.textVersion);
  const [ready, setReady] = useState(false);
  const [state, setState] = useState<ConsentState | null>(null);
  const [gpc, setGpc] = useState(false);
  const [prefsOpen, setPrefsOpen] = useState(false);
  const opener = useRef<HTMLElement | null>(null);

  useEffect(() => {
    // 挂载后读取浏览器状态（外部系统同步），SSR 与首帧一律按未同意处理
    const g = detectGpc(typeof navigator === "undefined" ? undefined : (navigator as { globalPrivacyControl?: unknown }));
    const s = readBrowserConsent();
    setGpc(g); // eslint-disable-line react-hooks/set-state-in-effect -- 挂载时同步浏览器 Cookie 与 GPC 信号
    setState(s);
    setReady(true);
    if (g) void syncGpc(s);
  }, []);

  const eff = effectiveConsent(state, gpc);
  // layout effect：先于子组件的 passive effect（页面级埋点、GA4 加载器补发队列）执行，避免同一次提交里事件被当作“未同意”丢弃
  useLayoutEffect(() => {
    setAnalyticsAllowed(ready && eff.analytics);
  }, [ready, eff.analytics]);

  const save = useCallback(
    (choice: { analytics: boolean; advertising: boolean }, source: "BANNER" | "FORM" = "BANNER") => {
      const next = decide(state, choice, gpc, Math.floor(Date.now() / 1000), pendingVisitorId());
      if (!next.analytics) {
        discardQueued();
        clearLocalViews();
        if (state?.analytics) clearAnalyticsCookies();
      }
      writeBrowserConsent(next);
      setState(next);
      setPrefsOpen(false);
      void syncConsent(next, source);
      opener.current?.focus?.();
    },
    [state, gpc],
  );

  const openPreferences = useCallback(() => {
    opener.current = (typeof document !== "undefined" ? document.activeElement : null) as HTMLElement | null;
    setPrefsOpen(true);
  }, []);

  const banner = ready && !state && !prefsOpen && config?.bannerEnabled !== false;
  const asking = !ready || banner || prefsOpen;
  const value = useMemo<ConsentContextValue>(
    () => ({ ready, state, asking, gpc, analytics: eff.analytics, advertising: eff.advertising, save, openPreferences }),
    [ready, state, asking, gpc, eff.analytics, eff.advertising, save, openPreferences],
  );

  return (
    <ConsentContext.Provider value={value}>
      {children}
      {banner && (
        <ConsentBanner gpc={gpc} legalPages={legalPages} title={config?.title} body={config?.body} onSave={save} onManage={openPreferences} />
      )}
      {prefsOpen && (
        <PreferenceCenter
          gpc={gpc}
          legalPages={legalPages}
          initial={effectiveConsent(state, gpc)}
          onSave={(c) => save(c, "FORM")}
          onClose={() => {
            setPrefsOpen(false);
            opener.current?.focus?.();
          }}
        />
      )}
    </ConsentContext.Provider>
  );
}

function GpcNotice() {
  const t = useTranslations("consent.consentProvider");
  return (
    <p role="status" className="rounded border border-success-700 px-3 py-2 text-sm text-success-700" data-testid="gpc-notice">{t("globalPrivacyControlSignalDetected")}</p>
  );
}

/** 横幅显示期间在页面底部留出同样高度，键盘聚焦与滚动定位也让开它，免得挡住表单末尾（cn-#141）。 */
function useReservedBottomSpace(ref: RefObject<HTMLElement | null>) {
  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    const reserve = () => {
      const space = `${el.offsetHeight}px`;
      document.body.style.paddingBottom = space;
      document.documentElement.style.scrollPaddingBottom = space;
    };
    reserve();
    const observer = typeof ResizeObserver === "undefined" ? null : new ResizeObserver(reserve);
    observer?.observe(el);
    return () => {
      observer?.disconnect();
      document.body.style.paddingBottom = "";
      document.documentElement.style.scrollPaddingBottom = "";
    };
  }, [ref]);
}

function ConsentBanner({
  gpc,
  legalPages,
  title,
  body,
  onSave,
  onManage,
}: {
  gpc: boolean;
  legalPages: boolean;
  /** 后台配置的文案（纯文本），为空用内置文案 */
  title?: string;
  body?: string;
  onSave: (c: { analytics: boolean; advertising: boolean }) => void;
  onManage: () => void;
}) {
  const t = useTranslations("consent.consentProvider");
  // 中国站没有 CCPA 收集说明页，链到隐私政策（C5-2b）
  const country = useSiteCountry();
  const banner = useRef<HTMLElement>(null);
  useReservedBottomSpace(banner);
  return (
    <section
      ref={banner}
      aria-label={t("cookieConsent")}
      className="fixed inset-x-0 bottom-0 z-40 border-t border-line bg-surface shadow-[0_-2px_8px_rgba(0,0,0,0.08)] lg:inset-x-auto lg:bottom-4 lg:left-4 lg:w-72 lg:rounded-lg lg:border"
    >
      <div className="space-y-3 px-4 py-4">
        <h2 className="text-base font-semibold">{title ?? t("yourCookieChoices")}</h2>
        <p className="text-sm">{body ?? t("weUseEssentialCookiesTo")}{legalPages && (
            <>
              {t.rich("seeOurNoticeAtCollection", { link: (chunks) => <Link className="text-brand-600 underline" href={collectionNoticeHref(country)}>{chunks}</Link> })}</>
          )}
        </p>
        {gpc && <GpcNotice />}
        <div className="flex flex-wrap gap-2">
          <button
            type="button"
            className="min-h-11 rounded-[var(--radius-control)] bg-brand-600 px-4 text-sm font-medium text-white hover:bg-brand-700"
            onClick={() => onSave({ analytics: true, advertising: !gpc })}
          >{t("acceptAll")}</button>
          <button
            type="button"
            className="min-h-11 rounded-[var(--radius-control)] border border-line px-4 text-sm font-medium text-ink hover:bg-surface-muted"
            onClick={() => onSave({ analytics: false, advertising: false })}
          >{t("rejectNonEssential")}</button>
          <button
            type="button"
            className="min-h-11 rounded-[var(--radius-control)] px-4 text-sm font-medium text-brand-600 underline hover:bg-surface-muted"
            onClick={onManage}
          >{t("managePreferences")}</button>
        </div>
      </div>
    </section>
  );
}

function PreferenceCenter({
  gpc,
  legalPages,
  initial,
  onSave,
  onClose,
}: {
  gpc: boolean;
  legalPages: boolean;
  initial: { analytics: boolean; advertising: boolean };
  onSave: (c: { analytics: boolean; advertising: boolean }) => void;
  onClose: () => void;
}) {
  const t = useTranslations("consent.consentProvider");
  // 中国站没有“隐私选择”页（cn-#76）
  const country = useSiteCountry();
  const [analytics, setAnalytics] = useState(initial.analytics);
  const [advertising, setAdvertising] = useState(initial.advertising);
  const dialog = useRef<HTMLDivElement>(null);

  useEffect(() => {
    dialog.current?.querySelector<HTMLElement>("input:not([disabled]), button")?.focus();
  }, []);

  // 模态框焦点陷阱与 Esc 关闭（WCAG 2.1.2、2.4.3）
  const onKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === "Escape") {
      e.preventDefault();
      onClose();
      return;
    }
    if (e.key !== "Tab" || !dialog.current) return;
    const items = Array.from(
      dialog.current.querySelectorAll<HTMLElement>("input:not([disabled]), button:not([disabled]), a[href]"),
    );
    if (items.length === 0) return;
    const first = items[0];
    const last = items[items.length - 1];
    if (e.shiftKey && document.activeElement === first) {
      e.preventDefault();
      last.focus();
    } else if (!e.shiftKey && document.activeElement === last) {
      e.preventDefault();
      first.focus();
    }
  };

  return (
    <div className="fixed inset-0 z-50 flex items-end justify-center bg-ink/40 p-4 sm:items-center">
      <div
        ref={dialog}
        role="dialog"
        aria-modal="true"
        aria-labelledby="cookie-prefs-title"
        className="max-h-[90vh] w-full max-w-lg space-y-4 overflow-y-auto rounded-lg bg-surface p-5"
        onKeyDown={onKeyDown}
      >
        <h2 id="cookie-prefs-title" className="text-lg font-semibold">{t("cookiePreferences")}</h2>
        {gpc && <GpcNotice />}
        <fieldset className="space-y-3">
          <legend className="sr-only">{t("cookieCategories")}</legend>
          <Category
            id="cookie-necessary"
            label={t("strictlyNecessary")}
            description={t("signInCartCheckoutSecurity")}
            checked
            disabled
          />
          <Category
            id="cookie-analytics"
            label={t("analytics")}
            description={t("helpsUsUnderstandWhichPages")}
            checked={analytics}
            onChange={setAnalytics}
          />
          <Category
            id="cookie-advertising"
            label={t("advertising")}
            description={
              gpc
                ? t("offBecauseYourBrowserSent")
                : t("usedToMeasureAndPersonalize")
            }
            checked={advertising && !gpc}
            disabled={gpc}
            onChange={setAdvertising}
          />
        </fieldset>
        {legalPages && (
          <p className="text-sm">{t.rich(country === "CN" ? "learnMoreInOurPrivacyCn" : "learnMoreInOurPrivacy", { link: (chunks) => <Link className="text-brand-600 underline" href="/policies/privacy">{chunks}</Link>, link2: (chunks) => <Link className="text-brand-600 underline" href="/privacy-choices">{chunks}</Link> })}</p>
        )}
        <div className="flex flex-wrap justify-end gap-2">
          <button
            type="button"
            className="min-h-11 rounded-[var(--radius-control)] border border-line px-4 text-sm font-medium text-ink hover:bg-surface-muted"
            onClick={onClose}
          >{t("cancel")}</button>
          <button
            type="button"
            className="min-h-11 rounded-[var(--radius-control)] bg-brand-600 px-4 text-sm font-medium text-white hover:bg-brand-700"
            onClick={() => onSave({ analytics, advertising: advertising && !gpc })}
          >{t("saveChoices")}</button>
        </div>
      </div>
    </div>
  );
}

function Category({
  id,
  label,
  description,
  checked,
  disabled,
  onChange,
}: {
  id: string;
  label: string;
  description: string;
  checked: boolean;
  disabled?: boolean;
  onChange?: (v: boolean) => void;
}) {
  return (
    <div className="flex items-start gap-3">
      <input
        id={id}
        type="checkbox"
        className="mt-1 h-5 w-5"
        checked={checked}
        disabled={disabled}
        aria-describedby={`${id}-desc`}
        onChange={(e) => onChange?.(e.target.checked)}
      />
      <div>
        <label htmlFor={id} className="font-medium">
          {label}
        </label>
        <p id={`${id}-desc`} className="text-sm text-ink-muted">
          {description}
        </p>
      </div>
    </div>
  );
}

/** 页脚 “Cookie settings”：不受法律页面开关控制，撤回同意必须随时可用。 */
export function CookieSettingsButton({ className = "text-ink underline hover:text-brand-700" }: { className?: string }) {
  const t = useTranslations("consent.consentProvider");
  const { openPreferences } = useConsent();
  return (
    <button type="button" className={className} onClick={openPreferences}>{t("cookieSettings")}</button>
  );
}
