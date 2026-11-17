package com.yuanyuan.analytics.api;

import java.time.Instant;
import java.util.List;

/** 短链管理（管理后台；权限 analytics:link）。 */
public interface ShortLinkAdminApi {

    /**
     * 新建短链：目标必须是本站买家站地址（与买家站同协议、同主机、同端口），否则 ANA_TARGET_NOT_ALLOWED；码为 6 位 Base62 随机串（冲突重试）。
     * 入口幂等由接口层的 Idempotency-Key 负责。
     */
    ShortLinkView create(CreateShortLinkCommand command);

    /** 最近创建的短链（最多 limit 条，按 id 倒序），带累计点击。 */
    List<ShortLinkView> list(int limit);

    /** 停用（幂等）；不存在 ANA_SHORT_LINK_NOT_FOUND。停用后跳转到首页、不计点击。 */
    ShortLinkView disable(long id);

    /**
     * @param utmSource 等四项写进 utm JSON，跳转时拼到目标地址（目标地址已带同名参数时以目标地址为准）
     * @param createdBy 员工 id
     */
    record CreateShortLinkCommand(
            String targetUrl,
            String utmSource,
            String utmMedium,
            String utmCampaign,
            String utmContent,
            Long variantId,
            Long campaignId,
            long createdBy) {}

    /**
     * @param shortUrl 对外链接（{@code shop.analytics.go-base-url}/码；未配置时为买家站 /go/码）
     * @param clicks 累计真人点击（不含机器人）
     */
    record ShortLinkView(
            long id,
            String code,
            String shortUrl,
            String targetUrl,
            String resolvedUrl,
            String utmSource,
            String utmMedium,
            String utmCampaign,
            String utmContent,
            Long variantId,
            Long campaignId,
            String status,
            long clicks,
            long botClicks,
            long createdBy,
            Instant createdAt) {}
}
