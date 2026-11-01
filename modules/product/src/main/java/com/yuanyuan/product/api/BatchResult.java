package com.yuanyuan.product.api;

import java.util.List;
import java.util.Map;

/** 批量操作结果：failed 为 offerId → 失败原因码。 */
public record BatchResult(List<Long> succeeded, Map<Long, String> failed) {}
