package com.yuanyuan.scene.oversize;

import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.ext.fulfillment.PickInstructionExt;
import com.yuanyuan.spi.scene.SceneExtension;

/** 行级：大件两人搬运（平台 SPI 计划 R4 从 fulfillment 移入场景包）。 */
@Extension(point = PickInstructionExt.class, match = "tag:plat.oversize", priority = 30)
public class OversizeInstruction extends SceneExtension implements PickInstructionExt {
    @Override
    public String instruction(String lineTitle, boolean giftOrder) {
        return "OVERSIZE, two-person handling: " + lineTitle;
    }
}
