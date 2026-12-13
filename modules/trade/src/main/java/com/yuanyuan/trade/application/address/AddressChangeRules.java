package com.yuanyuan.trade.application.address;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.domain.DefaultOrderActionPolicy;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** 改地址的纯函数规则（从 {@link AddressChangeService} 拆出）：幂等键、风控请求号、试算原因码 → 错误码、地址转换。 */
final class AddressChangeRules {

    private AddressChangeRules() {}

    /** 幂等键落库（request_id ≤ 80）：过长的客户端键取 SHA-256。 */
    static String requestKey(String raw) {
        if (raw.length() <= 80) {
            return raw;
        }
        return "H:" + Hashes.sha256Hex(raw);
    }

    /** 风控 requestId（≤ 64）：按幂等键确定性生成，同一请求重试不重复计频。 */
    static String riskRequestId(String requestId) {
        return "addr:" + UUID.nameUUIDFromBytes(requestId.getBytes(StandardCharsets.UTF_8));
    }

    static BizException rejection(AddressChangePlanner.Plan plan) {
        return switch (plan.reasonCode()) {
            case "LIMIT_REACHED" ->
                plan.details().get("max") instanceof Integer max
                        ? new BizException(
                                TradeError.TRADE_ADDRESS_CHANGE_LIMIT, DefaultOrderActionPolicy.addressLimitReason(max))
                        : new BizException(TradeError.TRADE_ADDRESS_CHANGE_LIMIT);
            case "FEE_INCREASED" ->
                new BizException(
                        TradeError.TRADE_ADDRESS_FEE_INCREASED,
                        TradeError.TRADE_ADDRESS_FEE_INCREASED.defaultMessage(),
                        plan.details());
            case "UNDELIVERABLE" -> new BizException(TradeError.TRADE_ADDRESS_UNDELIVERABLE);
            case "SERVICE_NOT_COVERED" ->
                new BizException(com.yuanyuan.fulfillment.api.FulfillmentError.FUL_SERVICE_NOT_COVERED);
            case "OUTBOUND" -> new BizException(TradeError.TRADE_ADDRESS_LOCKED);
            case "DISPUTE_HOLD" -> new BizException(TradeError.TRADE_DISPUTE_HOLD);
            default ->
                new BizException(
                        TradeError.TRADE_ACTION_NOT_ALLOWED,
                        MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "addressNotChangeable"));
        };
    }

    static BizException failure(String reason) {
        if ("VERSION_MISMATCH".equals(reason)) {
            return new BizException(TradeError.TRADE_ADDRESS_VERSION_CONFLICT);
        }
        if ("UNDELIVERABLE".equals(reason)) {
            return new BizException(TradeError.TRADE_ADDRESS_UNDELIVERABLE);
        }
        if ("SUPPLIER_SUBMITTED".equals(reason)) {
            // 直发：采购单已提交给供应商且供应商不支持提交后改址（平台 SPI S6）
            return new BizException(
                    TradeError.TRADE_ADDRESS_LOCKED,
                    MessageText.variant(TradeError.TRADE_ADDRESS_LOCKED, "supplierSubmitted"));
        }
        return new BizException(TradeError.TRADE_ADDRESS_LOCKED);
    }

    static TaxProvider.TaxAddress taxAddress(ReceiverSnapshot r) {
        return new TaxProvider.TaxAddress(
                r.line1(), r.line2(), r.city(), r.state(), r.zip(), r.country() == null ? "US" : r.country());
    }

    /** 收件地址转换（与建履约单同口径）。 */
    /**
     * 新地址是否有可配送的基本要素：中国地址邮编选填，看省份与区划码（cn-#24，设计 23 §5.5）；
     * 美国地址要州与邮编。
     */
    static boolean deliverableShape(ReceiverSnapshot r) {
        if (r.state() == null) {
            return false;
        }
        if ("CN".equals(r.country())) {
            return r.regionCode() != null && !r.regionCode().isBlank();
        }
        return r.zip() != null;
    }

    static FulfillmentApi.PostalAddressDto address(ReceiverSnapshot r) {
        return r == null
                ? null
                : new FulfillmentApi.PostalAddressDto(
                        r.name(),
                        null,
                        r.line1(),
                        r.line2(),
                        r.city(),
                        r.state(),
                        r.zip(),
                        r.country(),
                        r.phone(),
                        r.district(),
                        r.regionCode());
    }
}
