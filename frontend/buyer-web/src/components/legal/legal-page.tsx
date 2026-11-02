import type { ReactNode } from "react";
import { LEGAL_DRAFT, LEGAL_DRAFT_DATE, LEGAL_DRAFT_LABEL } from "@/lib/legal";

/**
 * 法律与政策页面外壳：草稿期间在顶部显著标注 “Draft — pending legal review”（用户决定 #3）。
 * 正文用语义化标题（h1 → h2 → h3），便于读屏器导航（WCAG 1.3.1、2.4.6）。
 */
export function LegalPage({
  title,
  intro,
  children,
}: {
  title: string;
  intro?: ReactNode;
  children: ReactNode;
}) {
  return (
    <article className="mx-auto max-w-3xl space-y-6 leading-relaxed" aria-labelledby="legal-title">
      {LEGAL_DRAFT && (
        <p
          role="note"
          className="rounded border-2 border-warning-700 bg-surface px-4 py-3 font-semibold text-warning-700"
          data-testid="legal-draft-banner"
        >
          {LEGAL_DRAFT_LABEL}. This text has not been reviewed by counsel and is not in effect.
        </p>
      )}
      <header className="space-y-1">
        <h1 id="legal-title" className="text-2xl font-semibold">
          {title}
        </h1>
        <p className="text-sm text-ink-muted">Last updated: {LEGAL_DRAFT_DATE}</p>
      </header>
      {intro && <div className="space-y-3">{intro}</div>}
      <div className="legal-body space-y-6">{children}</div>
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

/** 待律师确认的措辞（页面上显示 [LEGAL REVIEW] 前缀，便于律师逐条核对）。 */
export function LegalReview({ children }: { children?: ReactNode }) {
  return (
    <mark className="rounded bg-surface-muted px-1 text-warning-700" data-legal-review>
      [LEGAL REVIEW]{children ? <> {children}</> : null}
    </mark>
  );
}
