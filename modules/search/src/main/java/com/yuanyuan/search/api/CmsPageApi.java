package com.yuanyuan.search.api;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 帮助中心（内容管理子模块；管理后台 #15、买家端 #20，变更 iteration-5 #243–#245）。生效版本读时判定：页面 PUBLISHED 且
 * 版本 PUBLISHED、effective_at 已到的版本号最大的一版。已发布版本不可改，修改一律新建版本。写操作带 expectedVersion（页面行条件更新，冲突
 * CMS_PAGE_VERSION_CONFLICT），由调用方在同一事务写审计。
 */
public interface CmsPageApi {

    // ---------------------------------------------------------------- 买家端

    /** 帮助中心目录（不含正文），按分组与排序。 */
    List<HelpPageSummary> listHelpPages();

    Optional<HelpPageView> findHelpPage(String slug);

    /** 政策页当前生效版本（变更 iteration-5 #520）；帮助中心的目录与详情不含政策页。 */
    Optional<PolicyPageView> findPolicyPage(String slug);

    // ---------------------------------------------------------------- 管理后台

    List<CmsPageAdminView> listPages();

    /** @throws com.yuanyuan.common.BizException CMS_PAGE_NOT_FOUND */
    CmsPageDetailView getPage(long pageId);

    /** 新建页面并保存首个草稿。 */
    CmsPageDetailView createPage(CreateCmsPageCommand cmd);

    /** 保存草稿（没有草稿时新建下一版本，已有则覆盖；已发布版本不受影响）。 */
    CmsPageDetailView saveDraft(SaveCmsDraftCommand cmd);

    /** 修改分组与排序（立即生效）。 */
    CmsPageDetailView updateMeta(UpdateCmsMetaCommand cmd);

    /**
     * 发布当前草稿。effectiveAt 为空或已过 = 立即生效，将来时间 = 定时生效（到点前买家仍看上一版）。发 CmsPagePublished；
     * 定时版本到点时由 search.cms-effective-sweep 再发一次（materialChange = false，买家端据此失效缓存）。
     * materialChange 只允许 POLICY（触发 POLICY_UPDATE 分批告知，发布即告知、邮件写明生效日）。
     *
     * @throws com.yuanyuan.common.BizException CMS_PAGE_NO_DRAFT、CMS_PAGE_INVALID（HELP 不能标重大变更；政策页模板不合法）
     */
    CmsPageDetailView publish(PublishCmsPageCommand cmd);

    /**
     * 下线（买家端 404，版本保留）或恢复（有已发布版本回到 PUBLISHED，否则 DRAFT）。
     *
     * @throws com.yuanyuan.common.BizException CMS_PAGE_POLICY_NOT_ARCHIVABLE 政策页是法定披露，不能下线，只能发新版
     */
    CmsPageDetailView setArchived(long pageId, boolean archived, int expectedVersion, long operatorId);

    /** 把到点的定时版本再通告一次（幂等，条件更新）；由 worker 每分钟调用。 @return 通告条数 */
    int announceDueVersions();

    record HelpPageSummary(String slug, String title, String category, Instant updatedAt) {}

    record HelpPageView(String slug, String title, String category, String body, int versionNo, Instant effectiveAt) {}

    /** @param body 受限模板（见 PolicyTemplateValidator），事实值与站点配置由买家端渲染时插值 */
    record PolicyPageView(String slug, String title, String body, int versionNo, Instant effectiveAt) {}

    /**
     * @param liveVersionNo 买家当前看到的版本（无则为空）
     * @param draftVersionNo 待发布的草稿版本（无则为空）
     * @param scheduledAt 已发布但未到生效时间的最早一版的生效时间
     */
    record CmsPageAdminView(
            long id,
            String slug,
            String type,
            String title,
            String category,
            int sortOrder,
            String status,
            int version,
            Integer liveVersionNo,
            Integer draftVersionNo,
            Instant scheduledAt,
            Instant updatedAt) {}

    record CmsPageVersionView(
            int versionNo,
            String title,
            String body,
            String changeSummary,
            boolean materialChange,
            String status,
            Instant effectiveAt,
            Long publishedBy,
            Instant publishedAt,
            Instant updatedAt) {}

    record CmsPageDetailView(CmsPageAdminView page, List<CmsPageVersionView> versions) {}

    record CreateCmsPageCommand(
            String slug,
            String title,
            String category,
            Integer sortOrder,
            String body,
            String changeSummary,
            long operatorId) {}

    record SaveCmsDraftCommand(
            long pageId, String title, String body, String changeSummary, int expectedVersion, long operatorId) {}

    record UpdateCmsMetaCommand(
            long pageId, String category, Integer sortOrder, int expectedVersion, long operatorId) {}

    record PublishCmsPageCommand(
            long pageId, Instant effectiveAt, boolean materialChange, int expectedVersion, long operatorId) {
        public PublishCmsPageCommand(long pageId, Instant effectiveAt, int expectedVersion, long operatorId) {
            this(pageId, effectiveAt, false, expectedVersion, operatorId);
        }
    }
}
