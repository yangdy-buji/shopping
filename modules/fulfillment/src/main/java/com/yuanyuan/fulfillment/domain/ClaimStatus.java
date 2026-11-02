package com.yuanyuan.fulfillment.domain;

/** 包裹理赔状态（package.claim_status 存字符串；一期客服在 EasyPost 后台提交后回填 FILED / PAID / DENIED）。 */
public enum ClaimStatus {
    NONE,
    FILED,
    PAID,
    DENIED
}
