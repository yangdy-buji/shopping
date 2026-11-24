package com.yuanyuan.b2b.api;

import java.time.Instant;
import java.util.List;

/** B2B 展示类目（后台）：新建或编辑、启停、列表。写操作成功后标记站点待发布。 */
public interface CategoryAdminApi {

    /**
     * id 为空 = 新建；否则按 version 乐观锁编辑（过期 B2B_CONFLICT）。categoryIds 只能是 product 域的叶子前台类目，整体替换。
     * 封面可以没有（有则须是公开前缀下的图片且替代文本双语）；已启用且有已发布内容的类目不能改成没有封面（B2B_CATEGORY_IN_USE）。
     * 名称、简介、封面替代文本不能含违禁词（B2B_CONTENT_BLOCKED，启用时再查一次）：类目没有单独的发布，保存后直接上站。
     */
    long save(SaveB2bCategoryCommand cmd);

    /** 停用时若仍有已发布的展示内容，B2B_CATEGORY_IN_USE。 */
    void setEnabled(long id, int version, boolean enabled, long operatorId);

    List<B2bCategoryView> list();

    /** 不存在 B2B_NOT_FOUND。 */
    B2bCategoryView get(long id);

    record SaveB2bCategoryCommand(
            Long id,
            Integer version,
            String slug,
            Bilingual name,
            Bilingual intro,
            String coverKey,
            Bilingual coverAlt,
            int sort,
            List<Long> categoryIds,
            long operatorId) {}

    record B2bCategoryView(
            long id,
            int version,
            String slug,
            Bilingual name,
            Bilingual intro,
            String coverKey,
            Bilingual coverAlt,
            int sort,
            boolean enabled,
            List<Long> categoryIds,
            Instant updatedAt) {}
}
