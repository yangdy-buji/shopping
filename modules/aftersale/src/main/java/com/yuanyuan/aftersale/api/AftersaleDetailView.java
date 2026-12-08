package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import java.util.List;

/**
 * 售后详情（买家与管理后台共用；买家视图不含内部备注与风控标记）。
 *
 * @param caseNo 升级或转客服的工单号
 * @param returnAddress 买家自寄退货的收件地址，只在自寄且等待寄回 / 寄回途中时有值
 */
public record AftersaleDetailView(
        AftersaleSummaryView summary,
        SystemTrigger systemTrigger,
        Responsibility responsibility,
        String description,
        List<AftersaleItemView> items,
        List<AftersaleGiftView> gifts,
        Money refundFreight,
        Money sellerBorneFreight,
        Money returnLabelFee,
        Money giftDeduction,
        String refundNo,
        String linkedAftersaleNo,
        String caseNo,
        ReturnShipmentView returnShipment,
        List<LogView> timeline,
        List<String> actions,
        ReturnAddressView returnAddress) {

    /** 旧签名：没有自寄退货地址（小程序审计 S3，cn-#60 追加）。 */
    public AftersaleDetailView(
            AftersaleSummaryView summary,
            SystemTrigger systemTrigger,
            Responsibility responsibility,
            String description,
            List<AftersaleItemView> items,
            List<AftersaleGiftView> gifts,
            Money refundFreight,
            Money sellerBorneFreight,
            Money returnLabelFee,
            Money giftDeduction,
            String refundNo,
            String linkedAftersaleNo,
            String caseNo,
            ReturnShipmentView returnShipment,
            List<LogView> timeline,
            List<String> actions) {
        this(
                summary,
                systemTrigger,
                responsibility,
                description,
                items,
                gifts,
                refundFreight,
                sellerBorneFreight,
                returnLabelFee,
                giftDeduction,
                refundNo,
                linkedAftersaleNo,
                caseNo,
                returnShipment,
                timeline,
                actions,
                null);
    }
}
