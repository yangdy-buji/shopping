package com.yuanyuan.aftersale.domain.ext;

import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicySnapshot;
import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import org.springframework.stereotype.Component;

/** 不退不换商品（plat.final_sale，下单快照）无理由退货窗口为 0，仍可按质量问题申请（iteration-5 #359）。 */
@Component
@Extension(point = AftersalePolicyExt.class, match = "tag:plat.final_sale")
public class FinalSaleAftersalePolicy extends PlatformExtension implements AftersalePolicyExt {

    @Override
    public PolicySnapshot apply(PolicySnapshot current) {
        return new PolicySnapshot(
                0,
                current.refundOnly(),
                current.freeReturn(),
                current.policyVersion() == null ? "final_sale" : current.policyVersion(),
                current.qualityHours());
    }
}
