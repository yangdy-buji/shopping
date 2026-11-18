package com.yuanyuan.scene.lithium;

import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.ext.fulfillment.PickInstructionExt;
import com.yuanyuan.spi.scene.SceneExtension;

/** 行级：锂电池贴标（平台 SPI 计划 R4 从 fulfillment 移入场景包）。 */
@Extension(point = PickInstructionExt.class, match = "tag:plat.lithium_battery", priority = 40)
public class LithiumBatteryInstruction extends SceneExtension implements PickInstructionExt {
    @Override
    public String instruction(String lineTitle, boolean giftOrder) {
        return "LITHIUM BATTERY label required: " + lineTitle;
    }
}
