package com.yuanyuan.spi.supply;

import com.yuanyuan.common.Money;
import java.util.List;
import java.util.Optional;

/**
 * 提交给供应商的采购单。
 *
 * @param purchaseOrderNo 平台采购单号 = 幂等键：同一个号重复提交只产生一个供应商订单，结果未知时按它反查
 * @param mode 履约模式
 * @param shipTo 买家地址或平台仓地址
 * @param addressVersion 地址版本（改址时递增）
 * @param shipFromCountry 期望发货国家（ISO alpha-2）
 * @param preferredShippingOption 期望的物流方式（{@link ShippingQuote#optionCode()}）
 * @param lines 行（至少一行）
 * @param expectedTotal 预期总额
 * @param maxAcceptableTotal 可接受的最高总额：供应商应付超过它时包返回 {@link SubmitOutcome.Rejected}（{@link RejectReasonCode#PRICE_CHANGED}）
 * @param ownLabel 平台自带面单
 */
public record PurchaseOrderRequest(
        String purchaseOrderNo,
        FulfillmentMode mode,
        ShipTo shipTo,
        int addressVersion,
        String shipFromCountry,
        Optional<String> preferredShippingOption,
        List<PurchaseLine> lines,
        Money expectedTotal,
        Money maxAcceptableTotal,
        Optional<LabelRef> ownLabel) {

    public PurchaseOrderRequest {
        Models.text(purchaseOrderNo, "purchaseOrderNo");
        Models.required(mode, "mode");
        Models.required(shipTo, "shipTo");
        shipFromCountry = Models.orEmpty(shipFromCountry);
        preferredShippingOption = preferredShippingOption == null ? Optional.empty() : preferredShippingOption;
        lines = Models.nonEmpty(lines, "lines");
        Models.required(expectedTotal, "expectedTotal");
        Models.required(maxAcceptableTotal, "maxAcceptableTotal");
        ownLabel = ownLabel == null ? Optional.empty() : ownLabel;
    }

    /** 同一采购单换了地址（改址后重提）。 */
    public PurchaseOrderRequest withShipTo(ShipTo newShipTo, int newVersion) {
        return new PurchaseOrderRequest(
                purchaseOrderNo,
                mode,
                newShipTo,
                newVersion,
                shipFromCountry,
                preferredShippingOption,
                lines,
                expectedTotal,
                maxAcceptableTotal,
                ownLabel);
    }
}
