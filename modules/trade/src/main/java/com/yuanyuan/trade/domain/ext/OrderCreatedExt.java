package com.yuanyuan.trade.domain.ext;

import com.yuanyuan.common.ext.ExecutionPolicy;
import com.yuanyuan.common.ext.ExtensionPoint;
import com.yuanyuan.common.ext.ExtensionPointSpec;
import com.yuanyuan.common.ext.FailureMode;
import com.yuanyuan.events.trade.OrderCreated;
import java.util.List;

/**
 * 落单后追加（专题 §9.3）：事务提交后异步监听 OrderCreated 执行，返回要追加的订单标；失败跳过并告警（不影响订单）。
 * 一期没有生产实现（没有业务规则），规则要由业务决定（变更 iteration-5 #502）。
 */
@ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.SKIP)
public interface OrderCreatedExt extends ExtensionPoint {

    /**
     * @param entityType OrderTagApi 的 PARENT_ORDER / ORDER / ORDER_ITEM
     * @param value 标签值，可为空
     */
    record TagRequest(String entityType, String entityNo, String code, String value) {}

    List<TagRequest> onCreated(OrderCreated event);
}
