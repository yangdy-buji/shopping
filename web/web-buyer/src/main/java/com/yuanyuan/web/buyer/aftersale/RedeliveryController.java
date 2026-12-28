package com.yuanyuan.web.buyer.aftersale;

import com.yuanyuan.aftersale.api.AftersaleBuyerApi;
import com.yuanyuan.aftersale.api.AftersaleBuyerApi.RedeliveryAddress;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.user.api.BuyerApi;
import com.yuanyuan.web.buyer.aftersale.AftersaleResponses.AfsResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 退回发件人（地址原因）后的选择（售后“系统发起的售后”：7 天内可改地址免费重发一次；变更 iteration-4 #382）。
 * 地址只能从买家自己的地址簿选（addressId，按 BuyerApi.addressForOrder 解析，不属于本人返回地址不存在），新地址不进日志。
 * 可执行动作 CHOOSE_REDELIVERY 由售后 AftersaleActionPolicy 判定。
 */
@Tag(name = "buyer-aftersale")
@RestController
@RequestMapping("/api/buyer/v1/aftersales")
@BuyerOnly
class RedeliveryController {

    private final AftersaleBuyerApi aftersale;
    private final BuyerApi buyers;

    RedeliveryController(AftersaleBuyerApi aftersale, BuyerApi buyers) {
        this.aftersale = aftersale;
        this.buyers = buyers;
    }

    /** @param reship true = 改地址免费重发（addressId 必填）；false = 直接退款 */
    record AfsRedeliveryRequest(String requestId, Boolean reship, String addressId) {}

    @Operation(summary = "退回发件人后选择：改地址免费重发（只一次）或退款")
    @PostMapping("/{aftersaleNo}/redelivery")
    AfsResult redelivery(
            @PathVariable String aftersaleNo,
            @RequestBody AfsRedeliveryRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        long buyerId = Auth.buyer(http).accountId();
        boolean reship = Boolean.TRUE.equals(req.reship());
        RedeliveryAddress to = null;
        if (reship) {
            if (req.addressId() == null || req.addressId().isBlank()) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(
                                CommonError.COMMON_INVALID_ARGUMENT, "aftersale.redeliveryAddressRequired"));
            }
            to = address(buyers, buyerId, req.addressId(), "aftersale.redeliveryAddressRequired");
        }
        return AfsResult.of(aftersale.resolveReturnToSender(new AftersaleBuyerApi.ResolveReturnToSenderCommand(
                AftersaleController.requestId(key, req.requestId()), buyerId, aftersaleNo, reship, to)));
    }

    /** 按买家地址簿取地址（重发收货、自提订单的退货取件共用）；编号不对时提示 messageKey。 */
    static RedeliveryAddress address(BuyerApi buyers, long buyerId, String id, String messageKey) {
        long addressId;
        try {
            addressId = Long.parseLong(id.trim());
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, messageKey));
        }
        BuyerApi.Address a = buyers.addressForOrder(buyerId, addressId).address();
        return new RedeliveryAddress(
                a.receiverName(),
                a.line1(),
                a.line2(),
                a.city(),
                a.region(),
                a.postalCode(),
                a.country(),
                a.phone(),
                a.district(),
                a.regionCode());
    }
}
