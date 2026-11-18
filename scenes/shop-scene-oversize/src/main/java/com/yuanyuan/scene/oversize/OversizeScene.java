package com.yuanyuan.scene.oversize;

import com.yuanyuan.spi.scene.ScenePlugin;
import java.util.List;

/**
 * 场景包「大件」（平台 SPI 计划 R4）：带标签 {@code plat.oversize} 的商品行单独成组拆单、拣货单上打两人搬运指示。在业务身份配置
 * {@code shop.biz.identities.<身份>.scenes} 里写 {@code oversize} 启用。
 */
public class OversizeScene extends ScenePlugin {

    public OversizeScene() {
        super(
                "scene-oversize",
                "oversize",
                List.of("tag:plat.oversize"),
                OversizeSplitRule.class,
                OversizeInstruction.class);
    }
}
