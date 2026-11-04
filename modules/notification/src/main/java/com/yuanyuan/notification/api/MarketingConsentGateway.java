package com.yuanyuan.notification.api;

import java.util.Optional;

/**
 * 营销同意的读写（依赖倒置，同 {@link RecipientResolver}）：设计（通知与统计 §4）写“通知模块调用用户模块 ConsentApi.record”，
 * 但模块依赖只能是 user → notification，所以接口放在 notification.api，由用户模块实现。consent_state 仍是唯一来源。
 */
public interface MarketingConsentGateway {

    String SOURCE_FORM = "FORM";
    String SOURCE_UNSUBSCRIBE_LINK = "UNSUBSCRIBE_LINK";

    void record(ConsentWrite write);

    /**
     * 用户模块当前状态；从未记录（或账号已删除同意状态）返回空。
     *
     * @param channel EMAIL / SMS
     */
    Optional<Boolean> current(long userId, String channel);

    /**
     * @param channel EMAIL / SMS
     * @param source FORM（偏好中心）/ UNSUBSCRIBE_LINK（邮件退订）
     * @param textVersion 同意文案版本
     */
    record ConsentWrite(
            long userId,
            String channel,
            boolean granted,
            String source,
            String textVersion,
            NotificationPreferenceApi.Evidence evidence) {}
}
