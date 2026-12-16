import type { Metadata } from "next";
import { ContactEmail, LegalPage } from "@/components/legal/legal-page";
import { PrivacyChoicesPanel } from "@/components/legal/privacy-choices";
import { legalMetadata, POLICY_FACTS, requireLegalPages, requireUsOnlyLegalPage } from "@/lib/legal";
import { getTranslations } from "next-intl/server";

/*
 * Your Privacy Choices（设计变更 iteration-4 #140、#144）：授权代理与申诉说明与隐私政策一致。
 * 退出出售 / 共享（游客可提交）、敏感信息限制说明、Cookie 设置、访问 / 删除请求入口（须登录；后端 /api/buyer/v1/privacy/requests）。
 */
/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.privacyChoices");
  return legalMetadata(t("metaTitle"), t("metaDescription"));
}

export default async function PrivacyChoicesPage() {
  // 按美国州法写的页面，中国站 404（cn-#76），与其他美国专有页一致
  await requireUsOnlyLegalPage();
  const t = await getTranslations("page.privacyChoices");
  const legal = await requireLegalPages();
  return (
    <LegalPage
      title={t("yourPrivacyChoices")}
      intro={
        <>
          <p>{t("useThisPageToExercise", { privacyResponseDays: String(POLICY_FACTS.privacyResponseDays) })}</p>
          <p>{t.rich("youCanAlsoEmailAn", { contactEmail: () => <ContactEmail legal={legal} subject={t("privacyRequestSubject")} /> })}</p>
        </>
      }
    >
      <PrivacyChoicesPanel />
    </LegalPage>
  );
}
