package com.yuanyuan.user.api;

/** 同意用途（隐私与合规（美国）“同意与偏好管理”；consent_record.purpose）。 */
public enum ConsentPurpose {
    TERMS,
    PRIVACY_POLICY,
    ANALYTICS,
    ADVERTISING,
    SALE_SHARING,
    MARKETING_EMAIL,
    MARKETING_SMS,
    /**
     * 注册时确认已年满十四周岁（中国站 cn-#63）：只记 consent_record 证据（来源 SIGN_UP、版本为隐私政策版本、带渠道），不进 consent_state，
     * 不发 ConsentChanged。
     */
    MINIMUM_AGE
}
