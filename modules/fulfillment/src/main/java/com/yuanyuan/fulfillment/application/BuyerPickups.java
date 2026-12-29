package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SignedTokens;
import com.yuanyuan.fulfillment.api.BuyerPickupApi;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PickupOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.PickupOrderRow;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.api.MerchantApi.StoreView;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 见 {@link BuyerPickupApi}；交货本身在 {@link PickupDesk#selfCollect}，与店员交货同一套检查。 */
@Service
class BuyerPickups implements BuyerPickupApi {

    private static final int REFRESH_SECONDS = 60;

    private final FulfillmentStore s;
    private final VirtualStore keys;
    private final PickupOrderMapper pickups;
    private final MerchantApi merchants;
    private final PickupDesk desk;
    private final PickupShelfChecks shelf;
    private final SysConfig config;
    private final StorePlaces places;

    BuyerPickups(
            FulfillmentStore s,
            VirtualStore keys,
            PickupOrderMapper pickups,
            MerchantApi merchants,
            PickupDesk desk,
            PickupShelfChecks shelf,
            SysConfig config,
            StorePlaces places) {
        this.places = places;
        this.s = s;
        this.keys = keys;
        this.pickups = pickups;
        this.merchants = merchants;
        this.desk = desk;
        this.shelf = shelf;
        this.config = config;
    }

    @Override
    @Transactional(readOnly = true)
    public PickupInfo info(long buyerId, String orderNo, long storeId) {
        PickupOrderRow po = ofOrder(buyerId, orderNo);
        StoreView store = desk.store(po == null ? storeId : po.storeId);
        DeliveryOrderRow d = po == null ? null : s.delivery(po.deliveryNo);
        boolean open = d != null && PickupDesk.OPEN.contains(d.status);
        return new PickupInfo(
                d == null ? null : d.status,
                po == null ? null : PickupDesk.no(po.pickupSeq),
                po == null ? null : po.packageCount,
                po == null ? null : FulfillmentStore.instant(po.expectedReadyAt),
                po == null ? null : FulfillmentStore.instant(po.readyAt),
                po == null || po.holdFrom == null ? null : PickupDesk.deadline(po, store),
                po == null || uncollected(po) ? null : FulfillmentStore.instant(po.handedOverAt),
                open && (po.refundRequestedAt != null || po.cancelRequestedAt != null),
                open && po.cancelRequestedAt != null,
                po != null && selfAllowed(po, store),
                store != null ? store.name() : po == null ? null : po.storeName,
                store == null ? null : store.displayAddress(),
                store == null ? null : store.phone(),
                store == null ? Map.of() : PickupStores.hours(store.pickup().businessHours()),
                store == null ? Map.of() : PickupStores.hours(store.pickup().staffedHours()),
                store == null
                        ? List.of()
                        : store.pickup().businessHours().closedDates().stream()
                                .sorted()
                                .map(Object::toString)
                                .toList(),
                store == null ? null : store.pickup().note(),
                d != null
                        && DeliveryStatus.READY_FOR_PICKUP.name().equals(d.status)
                        && po.refundRequestedAt == null
                        && po.cancelRequestedAt == null
                        && shelf.needed(po),
                due(po),
                po != null && uncollected(po) ? FulfillmentStore.instant(po.handedOverAt) : null,
                po == null ? null : FulfillmentStore.instant(po.cancelUntil),
                store == null ? null : places.of(store));
    }

    @Override
    @Transactional(readOnly = true)
    public PickupCode code(long buyerId, String orderNo) {
        PickupOrderRow po = ofOrder(buyerId, orderNo);
        if (po == null) {
            throw new BizException(FulfillmentError.FUL_PICKUP_NOT_FOUND);
        }
        desk.requireCollectable(po);
        Instant exp = s.now().plus(config.getDuration("fulfillment.pickup.code-ttl", Duration.ofSeconds(90)));
        return new PickupCode(
                PickupDesk.no(po.pickupSeq),
                SignedTokens.issue(keys.hmacKey(), PickupDesk.CODE_PURPOSE, po.deliveryNo, exp),
                exp,
                keys.decrypt(po.codeCipher),
                REFRESH_SECONDS);
    }

    @Override
    @Transactional(readOnly = true)
    public ScannedPickup scan(long buyerId, String labelToken) {
        PickupOrderRow po = labeled(buyerId, labelToken);
        return view(po);
    }

    @Override
    @Transactional
    public ScannedPickup confirm(long buyerId, String labelToken, String device) {
        PickupOrderRow po = labeled(buyerId, labelToken);
        desk.selfCollect(po.deliveryNo, Hashes.sha256Hex(labelToken.trim()), buyerId, device, this::selfBlock);
        return view(pickups.selectOne(new QueryWrapper<PickupOrderRow>()
                .eq("delivery_no", po.deliveryNo)
                .last("FOR UPDATE")));
    }

    /** 标签对应的本人自提单；不是本人的只说“这不是你的包裹”。 */
    private PickupOrderRow labeled(long buyerId, String token) {
        PickupOrderRow po = token == null || token.isBlank()
                ? null
                : pickups.selectOne(
                        new QueryWrapper<PickupOrderRow>().eq("label_token_hash", Hashes.sha256Hex(token.trim())));
        if (po == null) {
            throw new BizException(FulfillmentError.FUL_PICKUP_LABEL_INVALID);
        }
        if (po.buyerId != buyerId) {
            throw new BizException(FulfillmentError.FUL_PICKUP_NOT_YOURS);
        }
        return po;
    }

    private ScannedPickup view(PickupOrderRow po) {
        StoreView store = desk.store(po.storeId);
        DeliveryOrderRow d = s.delivery(po.deliveryNo);
        boolean collected = po.handedOverAt != null && !uncollected(po);
        String block = collected ? null : desk.block(po, d, store, po.storeId);
        return new ScannedPickup(
                po.orderNo,
                PickupDesk.no(po.pickupSeq),
                po.packageCount,
                s.items(po.deliveryNo).stream()
                        .map(i -> new ScannedItem(i.title, new Quantity(i.quantity)))
                        .toList(),
                Money.of(po.payAmount, Currency.getInstance(po.currency)),
                collected ? FulfillmentStore.instant(po.handedOverAt) : null,
                collected
                        ? null
                        : block == null
                                ? selfBlock(po, store)
                                : "CANCEL_REQUESTED".equals(block)
                                        ? "REFUNDING"
                                        : "CLOSED".equals(block) ? "NOT_READY" : block,
                store == null ? po.storeName : store.name(),
                store == null ? null : store.phone(),
                store == null ? Map.of() : PickupStores.hours(store.pickup().staffedHours()),
                store == null ? Map.of() : PickupStores.hours(store.pickup().businessHours()));
    }

    /** 按逾期未取结案的，没有交到买家手里。 */
    private static boolean uncollected(PickupOrderRow po) {
        return PickupDesk.UNCOLLECTED.equals(po.handedMethod);
    }

    /** 自助特有的条件：门店现在开着自助、营业中、实付不超过上限。 */
    private String selfBlock(PickupOrderRow po, StoreView store) {
        if (store == null || !store.pickup().selfServiceEnabled()) {
            return "SELF_OFF";
        }
        if (po.dueAmount != null) {
            return "PRICE_DUE";
        }
        if (overLimit(po)) {
            return "OVER_LIMIT";
        }
        return store.pickup().businessHours().isOpen(s.now(), ZoneId.of(store.timezone())) ? null : "STORE_CLOSED";
    }

    private boolean selfAllowed(PickupOrderRow po, StoreView store) {
        return store != null
                && store.pickup().selfServiceEnabled()
                && !overLimit(po)
                && po.dueAmount == null
                && (po.holdFrom == null || s.now().isBefore(PickupDesk.deadline(po, store)));
    }

    private static Money due(PickupOrderRow po) {
        return po == null || po.dueAmount == null || po.handedOverAt != null
                ? null
                : Money.of(po.dueAmount, Currency.getInstance(po.currency));
    }

    private boolean overLimit(PickupOrderRow po) {
        return po.payAmount.compareTo(new BigDecimal(config.getString(PickupStores.SELF_MAX_AMOUNT, "500"))) > 0;
    }

    private PickupOrderRow ofOrder(long buyerId, String orderNo) {
        PickupOrderRow po = pickups.selectOne(new QueryWrapper<PickupOrderRow>()
                .eq("order_no", orderNo)
                .orderByDesc("id")
                .last("LIMIT 1"));
        return po == null || po.buyerId != buyerId ? null : po;
    }
}
