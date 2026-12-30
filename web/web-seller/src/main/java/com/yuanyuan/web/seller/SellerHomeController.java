package com.yuanyuan.web.seller;

import com.yuanyuan.aftersale.api.AftersaleListQuery;
import com.yuanyuan.aftersale.api.AftersaleQueue;
import com.yuanyuan.aftersale.api.AftersaleSellerApi;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.web.auth.StaffOnly;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.DeliveryOrderQuery;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.invoice.api.SellerInvoiceApi;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.merchant.api.SellerPermissions;
import com.yuanyuan.product.api.CatalogAdminApi.OfferQuery;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.product.api.OfferStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 首页待办（变更 iteration-5 #1066）。 */
@Tag(name = "seller-home")
@RestController
@RequestMapping("/api/seller/v1/home")
class SellerHomeController {

    private static final PageQuery ONE = new PageQuery(1, 1);

    private final SellerFulfillmentApi fulfillment;
    private final AftersaleSellerApi aftersales;
    private final OfferSellerApi offers;
    private final WarehouseAdminApi warehouses;
    private final SellerInvoiceApi invoices;
    private final SellerPaymentGate payment;

    SellerHomeController(
            SellerFulfillmentApi fulfillment,
            AftersaleSellerApi aftersales,
            OfferSellerApi offers,
            WarehouseAdminApi warehouses,
            SellerInvoiceApi invoices,
            SellerPaymentGate payment) {
        this.fulfillment = fulfillment;
        this.aftersales = aftersales;
        this.offers = offers;
        this.warehouses = warehouses;
        this.invoices = invoices;
        this.payment = payment;
    }

    /** 员工没有权限看的为空；本站不开发票时 invoicesToIssue 为空；paymentReady 为假时要先开通收款才能上架（#1074）。 */
    record SellerHomeJson(
            Long toShip,
            Long overdue,
            Long aftersaleToReview,
            Long returnsToInspect,
            Long onShelf,
            Boolean shippingReady,
            Boolean paymentReady,
            Long invoicesToIssue) {}

    @Operation(operationId = "sellerHome", summary = "待发货、待处理售后等数量")
    @GetMapping
    @StaffOnly
    SellerHomeJson home(HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        boolean ship = me.permissions().contains(SellerPermissions.ORDER_SHIP);
        boolean aftersale = me.permissions().contains(SellerPermissions.AFTERSALE);
        boolean product = me.permissions().contains(SellerPermissions.PRODUCT);
        long id = me.sellerId();
        return new SellerHomeJson(
                ship ? deliveries(id, "TO_SHIP") : null,
                ship ? deliveries(id, "OVERDUE") : null,
                aftersale ? aftersales(id, List.of(AftersaleStatus.WAIT_SELLER_AUDIT), null) : null,
                aftersale ? aftersales(id, List.of(), AftersaleQueue.WAIT_INSPECT) : null,
                product
                        ? offers.listOffers(id, new OfferQuery(OfferStatus.ON_SHELF, null, null, null, null, id), ONE)
                                .total()
                        : null,
                ship || product ? SellerShippingController.warehouse(warehouses, id) != null : null,
                payment.ready(id),
                me.permissions().contains(SellerPermissions.SETTLEMENT) && invoices.enabled()
                        ? invoices.list(id, true, null, ONE).total()
                        : null);
    }

    private long deliveries(long sellerId, String tab) {
        return fulfillment
                .listDeliveryOrders(new DeliveryOrderQuery(sellerId, tab, null, null, null, ONE))
                .total();
    }

    private long aftersales(long sellerId, List<AftersaleStatus> statuses, AftersaleQueue queue) {
        return aftersales
                .list(sellerId, new AftersaleListQuery(statuses, null, queue, null, null, null, null, ONE))
                .total();
    }
}
