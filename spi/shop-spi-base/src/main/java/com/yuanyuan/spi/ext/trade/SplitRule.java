package com.yuanyuan.spi.ext.trade;

import com.yuanyuan.spi.ext.ExecutionPolicy;
import com.yuanyuan.spi.ext.ExtensionPoint;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import com.yuanyuan.spi.ext.FailureMode;

/**
 * 拆单维度（专题 §9.3；平台 SPI 计划 R4 从 trade 的 {@code domain.ext} 搬到契约包 {@code com.yuanyuan.spi.ext.trade}，场景包（大件）要实现它，
 * 包实现的扩展点接口必须在共享白名单 {@code com.yuanyuan.spi} 下，变更 platform-spi #261）：命中的规则给出分组维度值，只有命中才进 groupKey，普通订单的 groupKey 不变。多个命中取优先级第一个，保证 groupKey 确定。
 */
@ExtensionPointSpec(policy = ExecutionPolicy.FIRST_MATCH, onFailure = FailureMode.SKIP)
public interface SplitRule extends ExtensionPoint {

    String dimension();
}
