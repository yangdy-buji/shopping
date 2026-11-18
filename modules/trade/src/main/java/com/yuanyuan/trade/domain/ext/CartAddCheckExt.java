package com.yuanyuan.trade.domain.ext;

import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.spi.ext.ExecutionPolicy;
import com.yuanyuan.spi.ext.ExtensionPoint;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import com.yuanyuan.spi.ext.FailureMode;

/**
 * 加购校验（专题“模型扩展与打标”§9.3，CartApi.add、changeSpec）：返回拒绝原因的文案；通过返回空。属性取值校验带规范化结果，仍在 LineAttrs（加购、改参数、提交共用，变更 iteration-5 #501）。
 */
@ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.REJECT)
public interface CartAddCheckExt extends ExtensionPoint {

    MessageText check(OfferSnapshotView offer);
}
