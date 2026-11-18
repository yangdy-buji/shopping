package com.yuanyuan.scene.lithium;

import com.yuanyuan.spi.scene.ScenePlugin;
import java.util.List;

/** 场景包「锂电池」（平台 SPI 计划 R4）：带标签 {@code plat.lithium_battery} 的商品行在拣货单上打锂电池贴标指示。配置里写 {@code lithium} 启用。 */
public class LithiumScene extends ScenePlugin {

    public LithiumScene() {
        super("scene-lithium", "lithium", List.of("tag:plat.lithium_battery"), LithiumBatteryInstruction.class);
    }
}
