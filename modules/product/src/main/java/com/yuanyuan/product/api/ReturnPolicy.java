package com.yuanyuan.product.api;

/** 退货政策：是否可退、天数、退货运费是否由买家承担、政策版本。 */
public record ReturnPolicy(boolean returnable, int returnDays, boolean buyerPaysReturnShipping, String policyVersion) {}
