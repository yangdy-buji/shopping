package com.yuanyuan.b2b.api;

import java.time.Instant;
import java.util.List;

/** B2B 展示类目（后台）：新建或编辑、启停、列表。写操作成功后标记站点待发布。 */
public interface CategoryAdminApi {

    /** id 为空 = 新建；否则按 version 乐观锁编辑（过期 B2B_CONFLICT）。categoryIds 只能是 product 域的叶子前台类目，整体替换。 */
    long save(SaveB2bCategoryCommand cmd);

    /** 停用时若仍有已发布的展示内容，B2B_CATEGORY_IN_USE。 */
    void setEnabled(long id, int version, boolean enabled, long operatorId);

    List<B2bCategoryView> list();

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
