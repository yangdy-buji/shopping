package com.yuanyuan.trade.domain.ext;

import com.yuanyuan.common.ErrorCode;
import com.yuanyuan.common.ext.ExecutionPolicy;
import com.yuanyuan.common.ext.ExtensionPoint;
import com.yuanyuan.common.ext.ExtensionPointSpec;
import com.yuanyuan.common.ext.FailureMode;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import java.util.Map;

/**
 * 提交校验（专题 §9.3）：SUBMIT 计价后、预占资源前逐行执行；返回错误码即阻断，调用方记废单。计价阻断（不可售等）与购物车共用 OfferCheckStep.verdict，不在这里（展示与执行同一判定）。
 */
@ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.REJECT)
public interface OrderSubmitCheckExt extends ExtensionPoint {

    /** @param attrs 买家在这一行选的扩展属性 */
    ErrorCode check(Map<String, ExtDefinitionView> defs, OfferSnapshotView offer, Map<String, String> attrs);
}
