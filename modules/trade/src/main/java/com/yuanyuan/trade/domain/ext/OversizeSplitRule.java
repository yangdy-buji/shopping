package com.yuanyuan.trade.domain.ext;

import com.yuanyuan.common.ext.Extension;
import org.springframework.stereotype.Component;

/** 大件单独成组（专题 §6）。 */
@Component
@Extension(point = SplitRule.class, match = "tag:plat.oversize")
public class OversizeSplitRule implements SplitRule {

    @Override
    public String dimension() {
        return "plat.oversize";
    }
}
