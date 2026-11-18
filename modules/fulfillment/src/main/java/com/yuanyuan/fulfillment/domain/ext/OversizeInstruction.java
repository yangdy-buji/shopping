package com.yuanyuan.fulfillment.domain.ext;

import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import org.springframework.stereotype.Component;

/** 行级：大件两人搬运。 */
@Component
@Extension(point = PickInstructionExt.class, match = "tag:plat.oversize", priority = 30)
public class OversizeInstruction extends PlatformExtension implements PickInstructionExt {
    @Override
    public String instruction(String lineTitle, boolean giftOrder) {
        return "OVERSIZE, two-person handling: " + lineTitle;
    }
}
