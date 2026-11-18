package com.yuanyuan.spi.supply;

import java.net.URI;

/**
 * 平台自带的面单（{@link SupplierCapability#BRING_YOUR_OWN_LABEL}）。
 *
 * @param carrierCode 平台承运商编码
 * @param trackingNo 运单号
 * @param labelUrl 面单文件地址（有时效的签名地址）
 */
public record LabelRef(String carrierCode, String trackingNo, URI labelUrl) {

    public LabelRef {
        Models.text(carrierCode, "label.carrierCode");
        Models.text(trackingNo, "label.trackingNo");
        Models.required(labelUrl, "label.labelUrl");
    }

    /** 签名地址可直接下载面单：不输出。 */
    @Override
    public String toString() {
        return "LabelRef[carrierCode=" + carrierCode + ", trackingNo=" + trackingNo + "]";
    }
}
