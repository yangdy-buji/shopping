package com.yuanyuan.web.buyer.invoice;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.invoice.api.InvoiceBuyerApi;
import com.yuanyuan.invoice.api.InvoiceTitleInput;
import com.yuanyuan.invoice.api.InvoiceView;
import com.yuanyuan.trade.api.BuyerOrderApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 电子发票（中国站 C3-4c，变更 cn-#39）：按子单申请开票与修改抬头、查看与下载。只能看自己的；站点不开电子发票时 INVOICE_DISABLED（404）。
 * 申请按子单幂等（同一抬头重复提交无变化），不需要 Idempotency-Key。页面随 C4-2。
 */
@Tag(name = "buyer-invoice")
@RestController
@RequestMapping("/api/buyer/v1/invoices")
@BuyerOnly
class InvoiceController {

    private final InvoiceBuyerApi invoices;
    private final BuyerOrderApi orders;

    InvoiceController(InvoiceBuyerApi invoices, BuyerOrderApi orders) {
        this.invoices = invoices;
        this.orders = orders;
    }

    @Operation(summary = "我的开票申请，新的在前（limit 1–100，缺省 20）")
    @GetMapping
    List<InvoiceView> list(@RequestParam(defaultValue = "20") int limit, HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        List<InvoiceView> all = invoices.list(userId, limit);
        Set<String> deleted = orders.deletedOrderNos(
                userId, all.stream().map(InvoiceView::orderNo).toList());
        return all.stream().filter(v -> !deleted.contains(v.orderNo())).toList();
    }

    @Operation(summary = "子单的开票申请与已开具的发票（含 PDF / OFD 下载地址）；没有申请 INVOICE_NOT_FOUND")
    @GetMapping("/{orderNo}")
    InvoiceView get(@PathVariable String orderNo, HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        orders.requireNotDeleted(userId, orderNo);
        return invoices.get(userId, orderNo);
    }

    @Operation(
            summary = "申请开票或修改抬头：子单已付款、未关闭（INVOICE_ORDER_NOT_ELIGIBLE）；子单完成后开具。开具后最多改一次抬头"
                    + "（INVOICE_TITLE_CHANGE_LIMIT，先红冲再重开）；开具中不能改（INVOICE_BUSY）。单位抬头须 15–20 位税号，专票只能单位抬头"
                    + "（INVOICE_TITLE_INVALID）")
    @PutMapping("/{orderNo}")
    InvoiceView apply(@PathVariable String orderNo, @RequestBody InvoiceTitleInput title, HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        orders.requireNotDeleted(userId, orderNo);
        return invoices.apply(userId, orderNo, title);
    }
}
