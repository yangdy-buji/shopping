package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.ext.ExecutionPolicy;
import com.yuanyuan.common.ext.ExtensionPoint;
import com.yuanyuan.common.ext.ExtensionPointSpec;
import com.yuanyuan.common.ext.FailureMode;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentView;

/**
 * 创建履约单时选择处理器（专题“模型扩展与打标”§9.3）：按履约类型与标签匹配变体，无匹配用默认实物处理器。幂等（履约单已存在）在选择之前判定，
 * 处理器都在调用方事务内。一期变体只有虚拟履约，没有按标签的生产变体（没有业务规则）。
 */
@ExtensionPointSpec(policy = ExecutionPolicy.FIRST_MATCH, onFailure = FailureMode.REJECT)
public interface FulfillmentHandler extends ExtensionPoint {

    FulfillmentView handle(FulfillCommand cmd, FulfillmentType type);
}
