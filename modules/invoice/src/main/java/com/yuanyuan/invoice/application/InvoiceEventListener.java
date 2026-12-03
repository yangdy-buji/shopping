package com.yuanyuan.invoice.application;

import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.trade.OrderCompleted;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 订阅子单完成与售后退款（cn-#39）：有开票申请时对账（开蓝票或红冲重开）。只写状态与记录，不调服务商（由定时任务提交）。
 * 对账在申请行锁内、按当前数据决定，重复投递无副作用。
 */
@Component
class InvoiceEventListener {

    private final InvoiceService service;
    private final InvoiceSettings settings;

    InvoiceEventListener(InvoiceService service, InvoiceSettings settings) {
        this.service = service;
        this.settings = settings;
    }

    @ApplicationModuleListener
    void on(OrderCompleted e) {
        if (settings.enabled()) {
            service.reconcile(e.bizNo());
        }
    }

    @ApplicationModuleListener
    void on(AftersaleRefunded e) {
        if (settings.enabled()) {
            service.reconcile(e.orderNo());
        }
    }
}
