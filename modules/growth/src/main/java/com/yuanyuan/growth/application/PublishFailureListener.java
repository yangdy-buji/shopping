package com.yuanyuan.growth.application;

import com.yuanyuan.events.growth.PostPublishFailed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 发布失败写收件箱（平台 SPI 计划 AGW，G3 #749 的遗留）：订阅 {@link PostPublishFailed}，经动作网关提交 {@code post.variant.retry}（来源 ROLE:system，
 * 策略起始 L0 = 只建议：收件箱里一条「发布失败、建议重试」，人可以忽略，或在帖子页修改后重新提交；策略升到 L1 后可在收件箱一键重试）。开关
 * {@code agent.gateway} 关闭或提交失败只记日志（工作台待办 GROWTH_PUBLISH_FAILED 与帖子页「发布结果」照常）。
 */
@Component
class PublishFailureListener {

    private static final Logger log = LoggerFactory.getLogger(PublishFailureListener.class);

    private final GrowthGateway gateway;

    PublishFailureListener(GrowthGateway gateway) {
        this.gateway = gateway;
    }

    @ApplicationModuleListener
    void on(PostPublishFailed e) {
        if (!gateway.enabled()) {
            return;
        }
        try {
            gateway.submit(
                    GrowthGateway.VARIANT_RETRY,
                    GrowthGateway.variant(e.variantId()),
                    new PostGatewayFlow.RetryRequest(
                            e.postId(), e.variantId(), e.occurredAt().toEpochMilli()),
                    GrowthGateway.SYSTEM);
        } catch (RuntimeException ex) {
            log.warn("帖子 {} 变体 {} 的发布失败通知提交到动作网关失败：{}", e.postId(), e.variantId(), ex.toString());
        }
    }
}
