package com.yuanyuan.notification.api;

/**
 * 买家可设置的通知偏好项（通知与统计 §4）。分类与渠道对应 notification_preference 的 category、channel：
 * <ul>
 *   <li>MARKETING_EMAIL / MARKETING_SMS：同意型，用户模块 consent_state 是唯一来源，表中为只读副本；没有记录视为未同意；</li>
 *   <li>MARKETING_INBOX：站内信中的营销类提醒（如优惠券到期），本模块存储，默认打开（站内信不是 CAN-SPAM / TCPA 意义上的外发消息）；</li>
 *   <li>REVIEW_INVITATION_EMAIL：邀评邮件（通知与统计 §2：TRANSACTIONAL，可单独关闭），本模块存储，默认打开；</li>
 *   <li>BACK_IN_STOCK_EMAIL：到货邮件（通知与统计 §2：MARKETING；依据是买家对具体商品的订阅，不要求营销同意，变更 iteration-5 #200），本模块存储，默认打开；</li>
 *   <li>TRANSACTIONAL_SMS：事务类短信（§4“可关闭短信渠道改收邮件”），本模块存储，默认打开。</li>
 * </ul>
 * 短信供应商（Twilio）到位前短信项 available = false：只能关闭、不能打开。
 */
public enum PreferenceKey {
    MARKETING_EMAIL("MARKETING", "EMAIL", true, false),
    MARKETING_SMS("MARKETING", "SMS", true, false),
    MARKETING_INBOX("MARKETING", "INBOX", false, true),
    REVIEW_INVITATION_EMAIL("REVIEW_INVITE", "EMAIL", false, true),
    BACK_IN_STOCK_EMAIL("BACK_IN_STOCK", "EMAIL", false, true),
    TRANSACTIONAL_SMS("TRANSACTIONAL", "SMS", false, true);

    private final String category;
    private final String channel;
    private final boolean consentBased;
    private final boolean defaultOptedIn;

    PreferenceKey(String category, String channel, boolean consentBased, boolean defaultOptedIn) {
        this.category = category;
        this.channel = channel;
        this.consentBased = consentBased;
        this.defaultOptedIn = defaultOptedIn;
    }

    public String category() {
        return category;
    }

    public String channel() {
        return channel;
    }

    /** 同意型：写入经用户模块（{@link MarketingConsentGateway}），本模块只存副本。 */
    public boolean consentBased() {
        return consentBased;
    }

    public boolean defaultOptedIn() {
        return defaultOptedIn;
    }

    /** 买家当前能否打开（短信渠道未接供应商时不能）。 */
    public boolean available() {
        return !"SMS".equals(channel);
    }
}
