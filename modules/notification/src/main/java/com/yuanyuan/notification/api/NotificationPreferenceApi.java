package com.yuanyuan.notification.api;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 通知偏好与退订（通知与统计 §4；迭代 6 切片 6B，变更 iteration-5 #150–#169）。调用方：web-buyer（偏好中心、一键退订、邀评退出）。
 * 营销同意的写入经 {@link MarketingConsentGateway} 落到用户模块，本模块的副本同步更新（退订立即生效），ConsentChanged 再按时间回写。
 */
public interface NotificationPreferenceApi {

    /** 买家的全部偏好项（固定顺序，含默认值）。 */
    List<PreferenceView> list(long userId);

    /** 当前是否打开（发送前校验、邀评设置页共用同一判定）。 */
    boolean isOptedIn(long userId, PreferenceKey key);

    /**
     * 修改偏好（登录后）。短信项 available = false 时打开抛 NOTIFY_PREFERENCE_NOT_AVAILABLE。
     *
     * @param evidence 同意证据（IP、UA），只进 consent_record
     */
    void update(long userId, PreferenceKey key, boolean optedIn, Evidence evidence);

    /** 令牌对应的退订项（不改变状态，落地页展示用）；令牌无效返回空。 */
    Optional<PreferenceKey> unsubscribeTopic(String token);

    /**
     * 邮件一键退订（RFC 8058，免登录签名令牌）：幂等。账号已注销时只校验令牌，不写任何数据。
     *
     * @return 退订的项；令牌无效返回空
     */
    Optional<PreferenceKey> unsubscribe(String token, Evidence evidence);

    /**
     * @param optedIn 当前状态
     * @param available 见 {@link PreferenceKey#available()}
     */
    record PreferenceView(PreferenceKey key, boolean optedIn, boolean available, Instant updatedAt) {}

    /** 同意证据（只用于 consent_record；toString 掩码）。 */
    record Evidence(String ip, String userAgent) {
        @Override
        public String toString() {
            return "Evidence[***]";
        }
    }
}
