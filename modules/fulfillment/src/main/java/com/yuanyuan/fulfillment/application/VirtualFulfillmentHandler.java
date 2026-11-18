package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentView;
import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import org.springframework.stereotype.Component;

/** 服务券、数字凭证、服务履约单：没有发货单与物流（迭代 5 切片 5A）。 */
@Component
@Extension(
        point = FulfillmentHandler.class,
        match = "fulfillment:VOUCHER,CREDENTIAL,SERVICE_APPOINTMENT",
        priority = 10)
public class VirtualFulfillmentHandler extends PlatformExtension implements FulfillmentHandler {

    private final VirtualFulfiller virtual;

    VirtualFulfillmentHandler(VirtualFulfiller virtual) {
        this.virtual = virtual;
    }

    @Override
    public FulfillmentView handle(FulfillCommand cmd, FulfillmentType type) {
        return virtual.fulfill(cmd, type);
    }
}
