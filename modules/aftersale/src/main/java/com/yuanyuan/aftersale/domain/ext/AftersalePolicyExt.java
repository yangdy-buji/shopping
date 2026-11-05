package com.yuanyuan.aftersale.domain.ext;

import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicySnapshot;
import com.yuanyuan.common.ext.ExecutionPolicy;
import com.yuanyuan.common.ext.ExtensionPoint;
import com.yuanyuan.common.ext.ExtensionPointSpec;
import com.yuanyuan.common.ext.FailureMode;

/** 售后政策（专题“模型扩展与打标”§9.3）：按下单快照的标签依次收紧政策，后一个拿到前一个的结果，取最严格；失败拒绝。 */
@ExtensionPointSpec(policy = ExecutionPolicy.REDUCE, onFailure = FailureMode.REJECT)
public interface AftersalePolicyExt extends ExtensionPoint {

    PolicySnapshot apply(PolicySnapshot current);
}
