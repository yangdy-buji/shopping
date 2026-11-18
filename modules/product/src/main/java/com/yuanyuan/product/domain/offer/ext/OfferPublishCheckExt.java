package com.yuanyuan.product.domain.offer.ext;

import com.yuanyuan.product.api.ShelfBlocker;
import com.yuanyuan.spi.ext.ExecutionPolicy;
import com.yuanyuan.spi.ext.ExtensionPoint;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import com.yuanyuan.spi.ext.FailureMode;

/**
 * 上架前校验（专题“模型扩展与打标”§9.3）：接在 OfferShelfPolicy 内部（展示原因、手动上架、自动上架共用一套判定）。返回阻断原因；通过返回空。
 */
@ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.REJECT)
public interface OfferPublishCheckExt extends ExtensionPoint {

    ShelfBlocker check();
}
