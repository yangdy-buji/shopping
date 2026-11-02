import Link from "next/link";
import { ContactEmail, LegalPage, Section } from "@/components/legal/legal-page";
import { legalMetadata, requireLegalPages } from "@/lib/legal";

/*
 * Accessibility Statement（设计变更 iteration-4 #140、#146；参照主流电商无障碍声明结构，自行措辞）。第三方人工审计尚未进行，不写成已完成。
 * 依据：买家端前端架构 §6（目标 WCAG 2.1 AA，CI 中 axe 与 Lighthouse 无障碍检查，上线前人工走查）；隐私与合规“无障碍”（不依赖浮层插件，第三方人工审计）。
 */
/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export const metadata = legalMetadata("Accessibility", "Our commitment to an accessible shopping experience and how to report a barrier.");

export default async function AccessibilityPage() {
  const legal = await requireLegalPages();
  return (
    <LegalPage
      title="Accessibility Statement"
      intro={
        <p>
          We want everyone to be able to shop with us, including people who use screen readers, keyboard navigation,
          magnification or voice control.
        </p>
      }
    >
      <Section id="standard" title="Our standard">
        <p>
          We aim to conform to the Web Content Accessibility Guidelines (WCAG) 2.1 Level AA, and design new components to
          WCAG 2.2 AA. We do not use accessibility overlay plug-ins.
        </p>
      </Section>
      <Section id="measures" title="What we do">
        <ul className="list-disc space-y-1 pl-6">
          <li>Semantic page structure, labeled form fields, visible keyboard focus and a &quot;Skip to main content&quot; link.</li>
          <li>Color contrast of at least 4.5:1 for text, and text alternatives for product images.</li>
          <li>Automated accessibility checks (axe and Lighthouse) on key pages — home, categories, search, product, cart, checkout and orders — on every change.</li>
          <li>Manual keyboard and screen reader checks (such as VoiceOver and NVDA) of new features.</li>
          <li>We plan to have the site reviewed by independent accessibility specialists and will update this statement with the results.</li>
        </ul>
      </Section>
      <Section id="limitations" title="Known limitations">
        <p>
          The card payment form is provided by our payment processor (Stripe) in a secure frame; we rely on the
          processor for its accessibility. Product descriptions supplied by brands may occasionally lack detailed image
          descriptions; tell us and we will fix them.
        </p>
      </Section>
      <Section id="feedback" title="Feedback and help">
        <p>
          If you run into a barrier, please tell us — include the page address and what happened. Use{" "}
          <Link className="text-brand-600 underline" href="/contact">
            Contact Us
          </Link>{" "}
          or email <ContactEmail legal={legal} subject="Accessibility feedback" />. We aim to respond within 2 business
          days, and we can help you find products and place an order by email in the meantime.
        </p>
      </Section>
    </LegalPage>
  );
}
