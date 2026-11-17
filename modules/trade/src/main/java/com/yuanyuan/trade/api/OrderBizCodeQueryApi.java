package com.yuanyuan.trade.api;

import java.util.Collection;
import java.util.Map;

/**
 * 按订单号批量查业务身份（只读；平台 SPI 计划 A3b，变更 platform-spi #14）。给下游单据写入 biz_code 与一次性回填用。
 *
 * <ul>
 *   <li>子单号返回子单自己的 {@code trade_order.biz_code}；</li>
 *   <li>父单号返回各子单身份的最近公共祖先（与父单级事件 OrderCreated / OrderAddressChanged 同一实现
 *       {@code trade.domain.BizCodes.commonAncestor}，变更 platform-spi #11）；没有公共祖先时为空串；</li>
 *   <li>同一个号既是子单号又是父单号时按子单；未知订单号不在结果里；null、空白与重复的号忽略。</li>
 * </ul>
 *
 * <p>注意调用方向：交易依赖支付与履约，这两个模块不能反向调用本接口（Maven 与 Modulith 依赖环）。
 */
public interface OrderBizCodeQueryApi {

    /** 单次最多 500 个订单号（去重前计数）。 */
    int MAX_BATCH = 500;

    /**
     * @return 订单号 → 业务身份编码；入参为空返回空 Map
     * @throws com.yuanyuan.common.BizException COMMON_INVALID_ARGUMENT（变体 trade.bizCodeBatchTooLarge）：超过 {@link #MAX_BATCH}
     */
    Map<String, String> bizCodesByOrderNos(Collection<String> orderNos);
}
