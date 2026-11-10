package com.yuanyuan.trade.domain.ext;

import com.yuanyuan.common.ext.ExecutionPolicy;
import com.yuanyuan.common.ext.ExtensionPoint;
import com.yuanyuan.common.ext.ExtensionPointSpec;
import com.yuanyuan.common.ext.FailureMode;

/**
 * 拆单维度（专题 §9.3）：命中的规则给出分组维度值，只有命中才进 groupKey，普通订单的 groupKey 不变。多个命中取优先级第一个，保证 groupKey 确定。
 */
@ExtensionPointSpec(policy = ExecutionPolicy.FIRST_MATCH, onFailure = FailureMode.SKIP)
public interface SplitRule extends ExtensionPoint {

    String dimension();
}
