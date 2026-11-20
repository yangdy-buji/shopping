package com.yuanyuan.growth.api;

import java.util.List;

/** 发布执行的后台操作（平台 SPI 计划 G3）：开关状态、人工发布登记。 */
public interface PublishAdminApi {

    PublishStatusView status();

    /**
     * 人工发布登记（新账号预热期的 MANUAL 任务：系统到点只提醒，由人在平台上发出后登记链接）。
     *
     * @param externalUrl 平台上的帖子地址（https）
     */
    VariantPublishResult markManualPublished(long variantId, String externalUrl, long operatorId);

    /**
     * @param publishEnabled 总开关 growth.publish（且 growth.enabled）
     * @param platformsEnabled 已放开自动发布的平台
     * @param providers 绑定的提供方（主用在前）
     */
    record PublishStatusView(boolean publishEnabled, List<Platform> platformsEnabled, List<String> providers) {}

    record VariantPublishResult(long variantId, String publishStatus, String externalUrl) {}
}
