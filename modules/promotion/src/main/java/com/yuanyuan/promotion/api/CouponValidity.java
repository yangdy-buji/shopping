package com.yuanyuan.promotion.api;

import java.time.Instant;

/**
 * 券有效期：FIXED 用 from / to，RELATIVE 用 days（领取后 N 天）。
 */
public record CouponValidity(ValidityType type, Instant from, Instant to, Integer days) {}
