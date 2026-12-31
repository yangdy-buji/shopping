package com.yuanyuan.web.buyer.growth;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.growth.api.GroupSaleApi;
import com.yuanyuan.web.buyer.site.PublicRateLimiter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 微信群群选页（cn-#168，小程序用）：不用登录就能看。下单走现有结算（BUY_NOW 多行），提交时带 {@code groupSaleCode} 归到群。
 * 购买记录不含昵称、头像等买家身份。
 */
@Tag(name = "buyer-group-sale")
@RestController
@RequestMapping("/api/buyer/v1/group-sales/{code}")
@PublicEndpoint
class GroupSaleController {

    private final GroupSaleApi sales;
    private final PublicRateLimiter limiter;

    GroupSaleController(GroupSaleApi sales, PublicRateLimiter limiter) {
        this.sales = sales;
        this.limiter = limiter;
    }

    record GroupSaleMoney(String amount, String currency) {
        static GroupSaleMoney of(Money m) {
            return m == null
                    ? null
                    : new GroupSaleMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    /**
     * @param price 同款有货规格里最低的现价
     * @param offerId price 对应的在售商品 id；singleOffer（整款只有一个在售规格）为 true 时可直接下单，否则先选规格
     * @param priceVaries 同款各规格价格不同，价格后写“起”
     * @param available 至少一个规格在售且有货
     */
    record GroupSaleItemResponse(
            String productId,
            String familyId,
            String title,
            String imageUrl,
            GroupSaleMoney price,
            GroupSaleMoney strikePrice,
            boolean priceVaries,
            String offerId,
            boolean singleOffer,
            boolean available) {}

    /**
     * @param open 还能下单；false 时页面只展示
     * @param cardImageUrl 分享卡片图（5:4）
     */
    record GroupSaleResponse(
            String code,
            String title,
            Instant endsAt,
            boolean open,
            String cardImageUrl,
            List<GroupSaleItemResponse> items) {}

    record GroupSalePurchasedItem(String title, String quantity) {}

    /** @param seq 本群第几笔 */
    record GroupSalePurchase(long seq, Instant paidAt, List<GroupSalePurchasedItem> items) {}

    record GroupSalePurchasesResponse(long total, List<GroupSalePurchase> records) {}

    @Operation(operationId = "groupSalePage", summary = "群选页（按分享码；价格为商品现价；码无效 GRW_GROUP_SALE_NOT_FOUND）")
    @GetMapping
    GroupSaleResponse page(@PathVariable String code) {
        GroupSaleApi.GroupSalePage p = sales.page(code);
        return new GroupSaleResponse(
                p.code(),
                p.title(),
                p.endsAt(),
                p.open(),
                p.cardImageUrl(),
                p.items().stream()
                        .map(i -> new GroupSaleItemResponse(
                                String.valueOf(i.productId()),
                                String.valueOf(i.familyId()),
                                i.title(),
                                i.imageUrl(),
                                GroupSaleMoney.of(i.price()),
                                GroupSaleMoney.of(i.strikePrice()),
                                i.priceVaries(),
                                i.offerId() == null ? null : String.valueOf(i.offerId()),
                                i.singleOffer(),
                                i.available()))
                        .toList());
    }

    @Operation(operationId = "groupSalePurchases", summary = "本群购买记录（已付款、没退完的订单，最新在前，最多 50 条；不含买家身份）")
    @GetMapping("/purchases")
    GroupSalePurchasesResponse purchases(@PathVariable String code, @RequestParam(defaultValue = "20") int limit) {
        GroupSaleApi.PurchaseRecords r = sales.records(code, limit);
        return new GroupSalePurchasesResponse(
                r.total(),
                r.records().stream()
                        .map(x -> new GroupSalePurchase(
                                x.seq(),
                                x.paidAt(),
                                x.items().stream()
                                        .map(i -> new GroupSalePurchasedItem(
                                                i.title(), i.quantity().toPlainString()))
                                        .toList()))
                        .toList());
    }

    @Operation(operationId = "groupSaleOpen", summary = "记一次打开（进入页面时调一次，失败不用重试）")
    @PostMapping("/opens")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void open(@PathVariable String code, HttpServletRequest http) {
        limiter.check(PublicRateLimiter.GROUP_SALE_OPEN, http.getRemoteAddr(), null);
        sales.recordOpen(code);
    }
}
