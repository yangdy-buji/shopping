package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import java.util.List;

/**
 * 售后详情（买家与管理后台共用；买家视图不含内部备注与风控标记）。
 *
 * @param caseNo 升级或转客服的工单号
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
        List<String> actions) {}
