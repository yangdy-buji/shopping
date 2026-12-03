package com.yuanyuan.invoice.application;

import com.yuanyuan.common.config.SysConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 开关与运行参数（cn-#39）：{@code shop.invoice.enabled}（缺省跟随 shop.site.tax-inclusive，中国站 application-cn.yml 显式打开）；运费税码读 sys_config {@value #FREIGHT_TAX_CODE}。 */
@Component
class InvoiceSettings {

    static final String FREIGHT_TAX_CODE = "invoice.freight-tax-code";

    private final boolean enabled;
    private final SysConfig config;

    InvoiceSettings(
            @Value("${shop.invoice.enabled:${shop.site.tax-inclusive:false}}") boolean enabled, SysConfig config) {
        this.enabled = enabled;
        this.config = config;
    }

    boolean enabled() {
        return enabled;
    }

    String freightTaxCode() {
        return config.getString(FREIGHT_TAX_CODE, "").strip();
    }
}
