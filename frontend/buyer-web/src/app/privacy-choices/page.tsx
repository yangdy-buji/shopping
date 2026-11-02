import { ContactEmail, LegalPage } from "@/components/legal/legal-page";
import { PrivacyChoicesPanel } from "@/components/legal/privacy-choices";
import { legalMetadata, POLICY_FACTS, requireLegalPages } from "@/lib/legal";

/*
 * Your Privacy Choices（设计变更 iteration-4 #140、#144）：授权代理与申诉说明与隐私政策一致。
 * 退出出售 / 共享（游客可提交）、敏感信息限制说明、Cookie 设置、访问 / 删除请求入口（须登录；后端 /api/buyer/v1/privacy/requests）。
 */
/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export const metadata = legalMetadata(
  "Your Privacy Choices",
  "Opt out of the sale and sharing of personal information and request access, correction or deletion.",
);

export default async function PrivacyChoicesPage() {
  const legal = await requireLegalPages();
  return (
    <LegalPage
      title="Your Privacy Choices"
      intro={
        <>
          <p>
            Use this page to exercise your privacy rights. We honor these choices for all U.S. customers and respond to
            verified requests within {POLICY_FACTS.privacyResponseDays} days.
          </p>
          <p>
            You can also email <ContactEmail legal={legal} subject="Privacy request" />. An authorized agent can submit a
            request for you with your signed written permission; we may ask you to verify your identity directly. If we
            decline your request, you can appeal by replying to our decision with &quot;Appeal&quot; in the subject line
            within 60 days, and we will respond in writing within 60 days.
          </p>
        </>
      }
    >
      <PrivacyChoicesPanel />
    </LegalPage>
  );
}
