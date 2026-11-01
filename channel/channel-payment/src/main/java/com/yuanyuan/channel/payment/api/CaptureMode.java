package com.yuanyuan.channel.payment.api;

/** AUTOMATIC：一期，确认即扣款；MANUAL：预留，授权后在打单或出库时 capture。 */
public enum CaptureMode {
    AUTOMATIC,
    MANUAL
}
