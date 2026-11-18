package com.yuanyuan.scene.gift;

import com.yuanyuan.spi.scene.ScenePlugin;
import java.util.List;

/**
 * 场景包「礼品单」（平台 SPI 计划 R4）：礼物订单（订单属性 {@code plat.gift_order=true}）整单礼品装箱单，买家给某一行选了礼品装箱单
 * （行属性 {@code plat.packing_slip=GIFT}）时该行礼品装箱单。在业务身份配置里写 {@code gift} 启用、子身份写 {@code -gift} 停用。
 */
public class GiftScene extends ScenePlugin {

    public GiftScene() {
        super(
                "scene-gift",
                "gift",
                List.of("attr:plat.gift_order=true", "attr:plat.packing_slip=GIFT"),
                GiftOrderInstruction.class,
                GiftSlipInstruction.class);
    }
}
