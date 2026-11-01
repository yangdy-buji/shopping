package com.yuanyuan.promotion.api;

import java.util.List;

/**
 * 满减规则：tiers 按 threshold 升序，命中最高一档。
 */
public record ThresholdRules(List<Tier> tiers) {}
