import { LegalPage, LegalReview } from "@/components/legal/legal-page";
import { PrivacyChoicesPanel } from "@/components/legal/privacy-choices";
import { legalMetadata, POLICY_FACTS, requireLegalPages } from "@/lib/legal";

/*
 * Your Privacy Choices — Draft — pending legal review（用户决定 #3）。
 * 退出出售 / 共享（游客可提交）、敏感信息限制说明、Cookie 设置、访问 / 删除请求入口（须登录；后端 /api/buyer/v1/privacy/requests）。
 */
/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export const metadata = legalMetadata(
  "Your Privacy Choices",
  "Opt out of the sale and sharing of personal information and request access, correction or deletion.",
);

export default async function PrivacyChoicesPage() {
  await requireLegalPages();
  return (
    <LegalPage
      title="Your Privacy Choices"
      intro={
        <p>
          Use this page to exercise your privacy rights. We respond to verified requests within{" "}
          {POLICY_FACTS.privacyResponseDays} days. <LegalReview>Authorized agent and appeal instructions.</LegalReview>
        </p>
      }
    >
      <PrivacyChoicesPanel />
    </LegalPage>
  );
}
