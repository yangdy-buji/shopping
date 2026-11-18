package com.yuanyuan.fulfillment.domain.ext;

import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import org.springframework.stereotype.Component;

/** 行级：锂电池贴标。 */
@Component
@Extension(point = PickInstructionExt.class, match = "tag:plat.lithium_battery", priority = 40)
public class LithiumBatteryInstruction extends PlatformExtension implements PickInstructionExt {
    @Override
    public String instruction(String lineTitle, boolean giftOrder) {
        return "LITHIUM BATTERY label required: " + lineTitle;
    }
}
