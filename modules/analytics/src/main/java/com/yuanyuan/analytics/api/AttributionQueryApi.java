package com.yuanyuan.analytics.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.util.List;

/** 订单归因结果（引流页「来源归因」4；K2 / K3 读取）。 */
public interface AttributionQueryApi {

    /** 子单的归因行（三种模型；LINEAR 每个触点一行）；未归因为空列表。 */
    List<AttributionView> byOrder(String orderNo);

    /**
     * @param model LAST_NON_DIRECT / FIRST / LINEAR
     * @param touchpointId 无触点时为空（source = direct）
     */
    record AttributionView(
            String orderNo,
            String model,
            Long touchpointId,
            String source,
            String medium,
            String campaign,
            String content,
            BigDecimal weight,
            Money revenue,
            String bizCode) {}
}
