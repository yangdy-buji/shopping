package com.yuanyuan.trade.domain.ext;

import com.yuanyuan.common.ErrorCode;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.spi.ext.ExecutionPolicy;
import com.yuanyuan.spi.ext.ExtensionPoint;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import com.yuanyuan.spi.ext.FailureMode;
import java.util.Map;

/**
 * 提交校验（专题 §9.3）：SUBMIT 计价后、预占资源前逐行执行；返回错误码即阻断，调用方记废单。计价阻断（不可售等）与购物车共用 OfferCheckStep.verdict，不在这里（展示与执行同一判定）。
 *
 * <p>超时 1 秒而不是缺省 100 毫秒：实现是纯内存判定，平时远小于 1 毫秒；进程刚启动时类加载与 CPU 争用可能让第一次超过 100 毫秒，
 * 超时即拒绝会误伤买家（变更 platform-spi #939）。
 */
@ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.REJECT, timeoutMs = 1_000)
public interface OrderSubmitCheckExt extends ExtensionPoint {

    /** @param attrs 买家在这一行选的扩展属性 */
    ErrorCode check(Map<String, ExtDefinitionView> defs, OfferSnapshotView offer, Map<String, String> attrs);
}
