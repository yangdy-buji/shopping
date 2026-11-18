package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentView;
import com.yuanyuan.spi.ext.ExecutionPolicy;
import com.yuanyuan.spi.ext.ExtensionPoint;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import com.yuanyuan.spi.ext.FailureMode;

/**
 * 创建履约单时选择处理器（专题“模型扩展与打标”§9.3）：按履约类型与标签匹配变体，无匹配用默认实物处理器。幂等（履约单已存在）在选择之前判定，
 * 处理器都在调用方事务内。一期变体只有虚拟履约，没有按标签的生产变体（没有业务规则）。
 */
// 处理器在调用方（交易支付成功推进）的事务内写库（建履约单、发货单），不是纯内存计算：超时放宽到 30 秒（与提供方缺省相同），
// 在调用线程上执行（inTransaction 缺省 true），超时在返回后判定（平台 SPI 计划 R3）
@ExtensionPointSpec(policy = ExecutionPolicy.FIRST_MATCH, onFailure = FailureMode.REJECT, timeoutMs = 30_000)
public interface FulfillmentHandler extends ExtensionPoint {

    FulfillmentView handle(FulfillCommand cmd, FulfillmentType type);
}
