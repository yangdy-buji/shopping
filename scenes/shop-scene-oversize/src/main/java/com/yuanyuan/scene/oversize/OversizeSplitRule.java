package com.yuanyuan.scene.oversize;

import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.ext.trade.SplitRule;
import com.yuanyuan.spi.scene.SceneExtension;

/** 大件单独成组（专题 §6）；平台 SPI 计划 R4 从 trade 移入场景包 scene-oversize。 */
@Extension(point = SplitRule.class, match = "tag:plat.oversize")
public class OversizeSplitRule extends SceneExtension implements SplitRule {

    @Override
    public String dimension() {
        return "plat.oversize";
    }
}
