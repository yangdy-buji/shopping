import type { ReactNode } from "react";
import { LEGAL_LAST_UPDATED } from "@/lib/legal";
import type { LegalIdentity } from "@/lib/site";
import { useTranslations } from "next-intl";

/**
 * 法律与政策页面外壳（设计变更 iteration-4 #140：已上线，不再显示草稿横幅）。
 * 正文用语义化标题（h1 → h2 → h3），便于读屏器导航（WCAG 1.3.1、2.4.6）。
 */
export function LegalPage({
  title,
  lastUpdated = LEGAL_LAST_UPDATED,
  intro,
  children,
}: {
  title: string;
  /** 单页另发新版时的生效日（如配送政策第 2 版）；缺省为全部政策页共用的日期；null 不显示（中国站联系我们页）。 */
  lastUpdated?: string | null;
  intro?: ReactNode;
  children: ReactNode;
}) {
  return (
    <LegalShell title={title} lastUpdated={lastUpdated}>
      {intro && <div className="space-y-3">{intro}</div>}
      <div className="legal-body space-y-6">{children}</div>
    </LegalShell>
  );
}

/** 页面外壳（标题与 Last updated）：静态页与 CMS 版本共用，保证 HTML 结构相同（变更 iteration-5 #520）。 */
export function LegalShell({ title, lastUpdated, children }: { title: string; lastUpdated: string | null; children: ReactNode }) {
  const t = useTranslations("legal.legalPage");
  return (
    <article className="mx-auto max-w-3xl space-y-6 leading-relaxed" aria-labelledby="legal-title">
      <header className="space-y-1">
        <h1 id="legal-title" className="text-2xl font-semibold">
          {title}
        </h1>
        {lastUpdated && <p className="text-sm text-ink-muted">{t("lastUpdated", { LEGAL_LAST_UPDATED: lastUpdated })}</p>}
      </header>
      {children}
    </article>
  );
}

export function Section({ id, title, children }: { id?: string; title: string; children: ReactNode }) {
  const hid = `${id ?? title.toLowerCase().replace(/[^a-z0-9]+/g, "-")}-h`;
  return (
    <section id={id} aria-labelledby={hid} className="space-y-3 scroll-mt-4">
      <h2 id={hid} className="text-xl font-semibold">
        {title}
      </h2>
      {children}
    </section>
  );
}

/** 运行时配置的联系邮箱（sys_config site.legal.contact-email）；未配置（中国站主体注册前，cn-#52）时链到联系页。 */
export function ContactEmail({ legal, subject }: { legal: LegalIdentity; subject?: string }) {
  const t = useTranslations("legal.legalPage");
  if (!legal.contactEmail) {
    return (
      <a className="text-brand-600 underline" href="/contact">
        {t("contactCustomerService")}
      </a>
    );
  }
  const href = `mailto:${legal.contactEmail}${subject ? `?subject=${encodeURIComponent(subject)}` : ""}`;
  return (
    <a className="text-brand-600 underline" href={href}>
      {legal.contactEmail}
    </a>
  );
}

/**
 * 邮寄地址（sys_config site.legal.address）：未配置时不留占位，改为请通过邮箱联系。
 * 用于需要书面通知的场合（仲裁争议通知、DMCA 通知、隐私请求）。
 */
export function MailingAddress({ legal, subject }: { legal: LegalIdentity; subject?: string }) {
  const t = useTranslations("legal.legalPage");
  if (legal.address) {
    return (
      <>{t.rich("byMailToOrBy", { entityName: legal.entityName, address: legal.address, contactEmail: () => <ContactEmail legal={legal} subject={subject} /> })}
      </>
    );
  }
  return (
    <>{t.rich("byEmailToWeWill", { contactEmail: () => <ContactEmail legal={legal} subject={subject} /> })}</>
  );
}

/** 可横向滚动的表格容器：窄屏时可用键盘聚焦滚动（axe scrollable-region-focusable，WCAG 2.1.1）。 */
export function TableScroll({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="overflow-x-auto focus-visible:outline focus-visible:outline-2" role="region" aria-label={label} tabIndex={0}>
      {children}
    </div>
  );
}
