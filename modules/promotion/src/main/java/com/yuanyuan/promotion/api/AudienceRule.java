package com.yuanyuan.promotion.api;

import java.util.Set;

/**
 * 人群：newBuyerOnly = 用户生命周期为 NEW 且占得新客名额（CustomerLifecycleApi，变更 #29）。
 */
public record AudienceRule(boolean newBuyerOnly, Set<String> segmentCodes, boolean requireVerifiedEmail) {}
