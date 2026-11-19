package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentView;
import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import org.springframework.stereotype.Component;

/**
 * 直发履约处理器（平台 SPI 计划 S6，评审页 B1）：挂在业务身份 {@code dropship.self.vsmall.2c}（及其子身份）上的平台默认实现。
 * 建履约单与发货单委托默认实物处理器（{@link FulfillCreator#handle}），区别只在发货单 {@code ship_mode = SUPPLIER}、交接时间 = 支付 + 冷静期、
 * 不生成拣货指示——这些按发货仓类型判定（{@link SupplierShipMode}），所以即使处理器选择落到默认处理器，直发发货单也照样成立（双保险）。
 * 冷静期后由 {@link SupplierHandoffService} 调供应链建采购单。留在履约模块而不是业务包：要用履约内部的建单逻辑与供应链 api（待定 S6-4）。
 */
@Component
@Extension(point = FulfillmentHandler.class, match = "biz:dropship.self.vsmall.2c", priority = 20)
class DropshipFulfillmentHandler extends PlatformExtension implements FulfillmentHandler {

    private final FulfillCreator creator;

    DropshipFulfillmentHandler(FulfillCreator creator) {
        this.creator = creator;
    }

    @Override
    public FulfillmentView handle(FulfillCommand cmd, FulfillmentType type) {
        return creator.handle(cmd, type);
    }
}
