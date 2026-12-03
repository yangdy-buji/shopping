package com.yuanyuan.invoice.api;

import java.util.List;

/** 买家开票（web-buyer /api/buyer/v1/invoices）。站点不开电子发票时一律 {@link InvoiceError#INVOICE_DISABLED}。 */
public interface InvoiceBuyerApi {

    /** 本站点是否开电子发票（shop.invoice.enabled）。 */
    boolean enabled();

    /**
     * 申请开票或修改抬头：子单已付款、未关闭；开具前可随意改，开具后最多改一次（先红冲再按新抬头重开）。子单完成后才开具。
     *
     * @throws com.yuanyuan.common.BizException INVOICE_ORDER_NOT_FOUND、INVOICE_ORDER_NOT_ELIGIBLE、INVOICE_TITLE_INVALID、
     *     INVOICE_BUSY、INVOICE_TITLE_CHANGE_LIMIT
     */
    InvoiceView apply(long userId, String orderNo, InvoiceTitleInput title);

    /** @throws com.yuanyuan.common.BizException INVOICE_NOT_FOUND（没有申请或不属于该买家） */
    InvoiceView get(long userId, String orderNo);

    /** 我的开票申请，新的在前，最多 limit 条（1–100）。 */
    List<InvoiceView> list(long userId, int limit);
}
