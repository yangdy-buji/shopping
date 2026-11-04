package com.yuanyuan.product.api;

import com.yuanyuan.product.api.ListingSkillPackApi.SkillFile;
import java.time.Instant;
import java.util.List;

/**
 * 技能包发布（管理后台“系统设置 / 发品技能包”；设计“公网访问与发布”：暂存、双人复核后发布、废弃旧版；切片 U4，变更 iteration-5 #270–#273）。
 *
 * <p>暂存即发起发布：按当前代码与线上规范生成不可变快照（包内示例须通过生产校验器），发起人记为发布人；复核人与发布人须是不同员工。
 */
public interface ListingSkillReleaseAdminApi {

    /**
     * 暂存当前代码版本。同版本已暂存且内容未变时原样返回；内容变了（或曾被驳回）替换快照并把发布人改为本次操作人。
     *
     * @param publicBaseUrl 快照内文档使用的公网根地址；配置了 shop.open.public-base-url 时以配置为准，否则必填
     * @throws com.yuanyuan.common.BizException LISTING_SKILL_VERSION_PUBLISHED 该版本已发布过（升版本后再发）；
     *     LISTING_SKILL_PACK_INVALID 示例未通过校验或 CHANGELOG 缺本版本段落；LISTING_SKILL_BASE_URL_REQUIRED
     */
    ReleaseView stage(long staffId, String publicBaseUrl);

    /**
     * 复核通过并发布：v1 / latest 立即指向新版本（其他实例最多延迟 30 秒）。
     *
     * @param expectedSha256 复核人看到的快照校验和，与当前不一致抛 LISTING_SKILL_SHA_MISMATCH
     * @throws com.yuanyuan.common.BizException LISTING_SKILL_REVIEW_REQUIRED 复核人就是发布人
     */
    ReleaseView approve(String version, long reviewerId, String expectedSha256);

    /** 复核驳回（复核人同样不能是发布人）；驳回后同版本可重新暂存。 */
    ReleaseView reject(String version, long reviewerId, String note);

    /**
     * 废弃：不再被别名与发现文件推荐，固定版本目录仍可下载。
     *
     * @throws com.yuanyuan.common.BizException LISTING_SKILL_LAST_PUBLISHED 不能废弃最后一个已发布版本
     */
    ReleaseView deprecate(String version, long staffId);

    List<ReleaseView> list();

    /** 快照内的文件清单（复核用）。 */
    List<ReleaseFile> files(String version);

    /** 下载快照（含未发布的，复核用）。 */
    SkillFile archive(String version);

    /** 总览：代码当前版本、线上稳定版本、配置的公网根地址（未配置为空）、各来源首次提交校验通过情况。 */
    ReleaseOverview overview(Instant since);

    /**
     * @param publishedBy 发布人（暂存人）
     * @param downloadCount 应用直接托管时 zip 与 SKILL.md 的请求数；上 CDN 后改看访问日志
     */
    record ReleaseView(
            long id,
            String version,
            int major,
            String specVersion,
            String archiveSha256,
            String baseUrl,
            String changelog,
            String status,
            Long publishedBy,
            Long approvedBy,
            Long rejectedBy,
            String rejectNote,
            Long deprecatedBy,
            Instant publishedAt,
            Instant deprecatedAt,
            long downloadCount,
            Instant createdAt) {}

    record ReleaseFile(String path, long size, String sha256) {}

    /**
     * 按来源统计：第一版提交（revision = 1）通过同步校验的比例。dryRun 校验不落库，因此口径是“首次提交”。
     *
     * @param firstSubmissions 第一版提交数
     * @param passed 其中通过同步校验的
     */
    record ClientPassRate(String clientType, long firstSubmissions, long passed) {}

    record ReleaseOverview(
            String buildVersion, String servedVersion, String configuredBaseUrl, List<ClientPassRate> passRates) {}
}
