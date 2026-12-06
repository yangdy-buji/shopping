import type { ReactNode } from "react";
import { LegalShell } from "@/components/legal/legal-page";
import { policyFactsFor } from "@/lib/legal";
import { fetchPolicyPage } from "@/lib/policy";
import { formatPolicyDate, PolicyTemplateError, renderPolicyTemplate } from "@/lib/policy-template";
import { getSiteSettings, type LegalIdentity } from "@/lib/site";

/**
 * 政策页（管理后台 #15，变更 iteration-5 #520–#523）：正文取 CMS 当前生效版本；取不到（后端不可用、没有版本）或模板不合法时显示内置静态内容。
 * 静态内容是迁移时的文本：CMS 发布过新版后回退会显示旧条款，所以回退要记错误日志，由日志告警发现。
 * 告警 shop-policy-static-fallback（Loki）按行首 “policy page fallback” 匹配：改这行文案时同步改规则（iteration-5 #768）。
 */
export async function PolicyPage({ slug, legal, fallback }: { slug: string; legal: LegalIdentity; fallback: ReactNode }) {
  const [page, settings] = await Promise.all([fetchPolicyPage(slug), getSiteSettings()]);
  if (!page) {
    console.error(`policy page fallback: slug=${slug}, reason=unavailable`);
    return fallback;
  }
  let nodes;
  try {
    // 退货天数等事实取站点设置（与售后资格判定同源，C5-2b）
    nodes = renderPolicyTemplate(page.body!, { legal, facts: policyFactsFor(settings.site) });
    // 生效时间不合法时这里抛 RangeError，同样回退
    formatPolicyDate(page.effectiveAt!);
  } catch (e) {
    if (!(e instanceof PolicyTemplateError) && !(e instanceof RangeError)) throw e;
    console.error(`policy page fallback: slug=${slug}, reason=invalid-template, version=${page.versionNo}`);
    return fallback;
  }
  return (
    <LegalShell title={page.title!} lastUpdated={formatPolicyDate(page.effectiveAt!)}>
      {nodes}
    </LegalShell>
  );
}
