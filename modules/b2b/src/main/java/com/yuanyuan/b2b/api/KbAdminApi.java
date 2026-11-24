package com.yuanyuan.b2b.api;

import java.time.Instant;
import java.util.List;

/** B2B 知识库（后台）：草稿与已发布版本分开，草稿不影响已发布版本。写操作成功后标记站点待发布。 */
public interface KbAdminApi {

    /** articleId 为空 = 新建文章（含 v1 草稿）；否则最新版本是草稿就更新它，已发布则新建下一版草稿。 */
    long saveDraft(SaveKbDraftCommand cmd);

    /** 发布最新草稿：中英文都完整（B2B_LISTING_NOT_PUBLISHABLE）且不含违禁词（B2B_CONTENT_BLOCKED）；最新版本已是已发布版本则无动作。 */
    void publish(long articleId, long operatorId);

    void setEnabled(long articleId, boolean enabled, long operatorId);

    /** category 为空 = 全部。 */
    List<KbArticleView> list(KbCategory category);

    KbArticleView get(long articleId);

    record SaveKbDraftCommand(
            Long articleId,
            String code,
            KbCategory category,
            int sort,
            Bilingual title,
            Bilingual body,
            long operatorId) {}

    record KbVersionView(long id, int versionNo, Bilingual title, Bilingual body, String status, Instant publishedAt) {}

    /** published 为当前对外版本（从未发布为 null）；latest 为最新版本（可能是草稿）。 */
    record KbArticleView(
            long id,
            String code,
            KbCategory category,
            int sort,
            boolean enabled,
            int version,
            long ownerId,
            KbVersionView published,
            KbVersionView latest) {}
}
