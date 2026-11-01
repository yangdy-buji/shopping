package com.yuanyuan.common.pii;

/** 个人信息类别，决定掩码方式。 */
public enum PiiType {
    EMAIL,
    PHONE,
    NAME,
    ADDRESS,
    /** 卡号：只保留后四位。 */
    CARD,
    /** IP 地址：保留前两段。 */
    IP,
    /** 其他个人信息：整体替换。 */
    GENERIC
}
