package com.yuanyuan.invoice.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 入驻商家给自己的订单开票（iteration-5 #1073；web-seller）：商家在自己的开票系统开具，再把号码与 PDF 传上来，买家在订单里下载。
 * sellerId 只取会话，别的商家的记录按不存在处理。
 */
public interface SellerInvoiceApi {

    String FILE_ROOT = "seller-invoices/";

    /** 商家发票文件的存放目录。 */
    static String filePrefix(long sellerId) {
        return FILE_ROOT + sellerId + "/";
    }

    boolean enabled();

    /** @param todo 只看等商家开票或红冲的，早的在前；@param orderNo 空为不限 */
    PageResult<SellerInvoiceView> list(long sellerId, boolean todo, String orderNo, PageQuery page);

    /**
     * 登记已开具的发票；对已登记的再调用即更正号码与文件。
     *
     * @throws com.yuanyuan.common.BizException INVOICE_NOT_FOUND、INVOICE_SELLER_TASK_CHANGED、INVOICE_NO_INVALID、
     *     INVOICE_FILE_INVALID
     */
    SellerInvoiceView issue(long sellerId, String recordNo, String invoiceNo, String fileKey, long staffId);

    /**
     * 退款或改抬头后，登记已开具的红字发票；还有应开金额时随即给出新的待开记录。
     *
     * @throws com.yuanyuan.common.BizException INVOICE_NOT_FOUND、INVOICE_NOT_MANUAL_RED、INVOICE_RED_NO_INVALID
     */
    SellerInvoiceView confirmRed(long sellerId, String recordNo, String redInvoiceNo, long staffId);

    /**
     * @param task 现在要商家做的；没有为空
     * @param issued 当前有效的发票；没有为空
     */
    record SellerInvoiceView(
            String orderNo,
            InvoiceStatus status,
            SellerInvoiceTitle title,
            SellerInvoiceTask task,
            IssuedSellerInvoice issued,
            Instant requestedAt) {}

    /** 开票必需，明文；不进日志与审计。 */
    record SellerInvoiceTitle(
            boolean company,
            boolean special,
            String name,
            String taxNo,
            String address,
            String phone,
            String bankName,
            String bankAccount,
            String email) {

        @Override
        public String toString() {
            return "SellerInvoiceTitle[***]";
        }
    }

    /** @param red true 要红冲 issued 那张，false 要开新的；@param lines 开新票时的内容，金额含税 */
    record SellerInvoiceTask(String recordNo, boolean red, Money amount, List<SellerInvoiceLine> lines) {}

    record SellerInvoiceLine(String name, BigDecimal quantity, Money amount) {}

    /** @param fileUrl 限时下载地址 */
    record IssuedSellerInvoice(String recordNo, String invoiceNo, Money amount, String fileUrl, Instant issuedAt) {}
}
