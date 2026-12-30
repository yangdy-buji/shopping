package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ClaimCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.CreateReturnLabelCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReturnLabelView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReturnLineDto;
import com.yuanyuan.fulfillment.api.FulfillmentApi.TrackReturnCommand;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.LabelFailReason;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.api.TrackStatus;
import com.yuanyuan.fulfillment.domain.ClaimStatus;
import com.yuanyuan.fulfillment.domain.GoodsNames;
import com.yuanyuan.fulfillment.domain.PackageVoidStatus;
import com.yuanyuan.fulfillment.domain.ParcelEstimator;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PackageItemRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 退货物流（履约“退货物流”）：
 * <ul>
 *   <li>预付退货面单：按 shipping_rule（direction = RETURN）选服务，EasyPost is_return = true（地址按原发货单传入，由渠道对调收发件人）；
 *       包裹 direction = RETURN、biz_no = 售后单号、应到邮编 = 退货仓邮编；发 ShippingLabelCharged（aftersaleNo）；面单 30 天有效。幂等键 aftersaleNo#1</li>
 *   <li>买家自寄：按运单号订阅轨迹（status = MANUAL）；运单号已被其他包裹使用时不抛错，记 claimed_tracking_no + TRACKING_REUSED，
 *       原运单签收时以风控标记发出 ReturnShipmentSigned（售后转人工）</li>
 *   <li>售后关闭：未扫描的退货面单作废申请退费；已扫描或无面单时忽略</li>
 * </ul>
 */
@Component
class ReturnService {

    static final Duration LABEL_VALIDITY = Duration.ofDays(30);
    static final Set<String> RETURN_LABEL_ACTIVE =
            FulfillmentStore.names(PackageStatus.LABELED, PackageStatus.MANUAL, PackageStatus.OUTBOUND);

    private final FulfillmentStore s;
    private final LabelPurchaser purchaser;
    private static final Logger log = LoggerFactory.getLogger(ReturnService.class);

    private final LabelService labels;
    private final VoidService voids;
    private final ChannelLogisticsApi channel;
    private final TransactionTemplate tx;

    ReturnService(
            FulfillmentStore s,
            LabelPurchaser purchaser,
            LabelService labels,
            VoidService voids,
            ChannelLogisticsApi channel,
            TransactionTemplate tx) {
        this.s = s;
        this.purchaser = purchaser;
        this.labels = labels;
        this.voids = voids;
        this.channel = channel;
        this.tx = tx;
    }

    /**
     * 为售后单买预付退货面单（按售后单幂等，重放返回已有面单）：从原订单的正常发货单取退货行的重量与危险品类别，按原收货地址与退货仓地址
     * 经 {@link LabelPurchaser} 买退货方向的面单；买不到时报 FUL_RETURN_LABEL_FAILED 并带失败原因，买到后另起事务保存退货包裹。
     */
    ReturnLabelView createReturnLabel(CreateReturnLabelCommand cmd) {
        if (cmd == null
                || cmd.aftersaleNo() == null
                || cmd.lines() == null
                || cmd.lines().isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        String key = cmd.aftersaleNo() + "#1";
        PackageRow existing = s.packages.selectOne(new QueryWrapper<PackageRow>().eq("idempotency_key", key));
        if (existing != null) {
            return view(existing);
        }
        List<DeliveryOrderRow> originals = s.deliveriesOf(cmd.orderNo()).stream()
                .filter(d -> "NORMAL".equals(d.deliveryType))
                .toList();
        if (originals.isEmpty()) {
            throw new BizException(FulfillmentError.FUL_DELIVERY_NOT_FOUND);
        }
        DeliveryOrderRow base = originals.getFirst();
        Map<Long, DeliveryItemRow> items = new LinkedHashMap<>();
        originals.forEach(d -> s.items(d.deliveryNo).forEach(i -> items.putIfAbsent(i.itemId, i)));
        List<ParcelEstimator.Line> lines = new ArrayList<>();
        BigDecimal value = BigDecimal.ZERO;
        String hazmat = null;
        for (ReturnLineDto l : cmd.lines()) {
            DeliveryItemRow i = items.get(l.itemId());
            if (i == null) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(
                                CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.unknownItem", l.itemId()));
            }
            lines.add(new ParcelEstimator.Line(i.itemId, l.quantity().value(), i.weightLb));
            value = value.add(i.payAmount.multiply(l.quantity().value()).divide(i.quantity, 2, RoundingMode.HALF_UP));
            hazmat = hazmat == null ? i.hazmatClass : hazmat;
        }
        if (cmd.pickupFrom() == null && PickupDesk.SHIP_MODE.equals(base.shipMode)) {
            // 收货地址是门店：没有另填取件地址就不能叫快递，转客服或由买家自寄
            throw new BizException(
                    FulfillmentError.FUL_RETURN_LABEL_FAILED,
                    FulfillmentError.FUL_RETURN_LABEL_FAILED.defaultMessage(),
                    Map.of("reason", LabelFailReason.ADDRESS_INVALID.name()));
        }
        FulfillmentStore.Receiver buyer = s.decrypt(base.receiverSnapshot);
        ChannelLogisticsApi.PostalAddress warehouse = s.warehouseAddress(base.sellerId, cmd.returnWarehouseId());
        LabelPurchaser.Outcome o = purchaser.buy(new LabelPurchaser.Request(
                base.sellerId,
                Direction.RETURN.name(),
                cmd.aftersaleNo(),
                key,
                warehouse,
                FulfillmentStore.channelAddress(
                        cmd.pickupFrom() == null ? buyer.address() : cmd.pickupFrom(), buyer.email(), null),
                lines,
                hazmat,
                BigDecimal.ZERO,
                null,
                null,
                null,
                null,
                false,
                GoodsNames.of(cmd.lines().stream()
                        .map(l -> items.get(l.itemId()).title)
                        .toList())));
        if (!o.ok()) {
            log.warn(
                    "return label failed: aftersale={} reason={} detail={}",
                    cmd.aftersaleNo(),
                    o.failure(),
                    o.failureDetail());
            throw new BizException(
                    FulfillmentError.FUL_RETURN_LABEL_FAILED,
                    FulfillmentError.FUL_RETURN_LABEL_FAILED.defaultMessage(),
                    Map.of("reason", o.failure().name()));
        }
        PackageRow saved = tx.execute(t -> saveReturnPackage(cmd, base.sellerId, warehouse.zip(), key, o));
        return view(saved);
    }

    /** 短事务写退货包裹与行并发 ShippingLabelCharged（PURCHASE，记到售后单）；并发重入时按幂等键返回已写的包裹。 */
    private PackageRow saveReturnPackage(
            CreateReturnLabelCommand cmd, long sellerId, String returnZip, String key, LabelPurchaser.Outcome o) {
        PackageRow again = s.packages.selectOne(new QueryWrapper<PackageRow>().eq("idempotency_key", key));
        if (again != null) {
            return again;
        }
        Instant now = s.now();
        PackageRow p = new PackageRow();
        p.id = s.ids.nextId();
        p.packageNo = s.nextPackageNo();
        p.direction = Direction.RETURN.name();
        p.bizNo = cmd.aftersaleNo();
        p.orderNo = cmd.orderNo();
        p.bizCode = s.bizCodeOf(cmd.orderNo());
        p.seq = 1;
        p.sellerId = sellerId;
        p.warehouseId = cmd.returnWarehouseId();
        labels.fill(p, o, now);
        p.chargeBuyer = cmd.chargeBuyer();
        p.insuredValue = null;
        p.destZip = returnZip;
        p.idempotencyKey = key;
        s.packages.insert(p);
        for (ReturnLineDto l : cmd.lines()) {
            PackageItemRow pi = new PackageItemRow();
            pi.id = s.ids.nextId();
            pi.packageNo = p.packageNo;
            pi.itemId = l.itemId();
            pi.quantity = l.quantity().value();
            s.packageItems.insert(pi);
        }
        labels.charged(p, null, cmd.aftersaleNo(), s.bizCodeOf(cmd.orderNo()));
        return p;
    }

    ReturnLabelView view(PackageRow p) {
        return new ReturnLabelView(
                p.packageNo,
                p.carrierCode,
                p.trackingNo,
                p.labelUrl,
                p.qrCodeUrl,
                p.postageCost == null
                        ? Money.zero(SiteContext.currency())
                        : Money.of(p.postageCost, SiteContext.currency()),
                p.labeledAt == null
                        ? null
                        : FulfillmentStore.instant(p.labeledAt).plus(LABEL_VALIDITY));
    }

    /**
     * 买家自寄退货登记单号（按售后单幂等）：建一个人工录入的退货包裹，订单、卖家、仓与业务身份沿用同一售后单的预付面单（没有面单时订单号记售后单号、
     * 卖家按自营 1）；单号已被其他包裹用过的不订阅轨迹，只记为声称单号并打 TRACKING_REUSED 风险标记。原预付面单已出单的作废退费。
     * 单号可用时订阅轨迹（带原收货人手机号后四位，顺丰查轨迹要用）。
     */
    void trackReturn(TrackReturnCommand cmd) {
        if (cmd == null
                || cmd.aftersaleNo() == null
                || cmd.trackingNo() == null
                || cmd.trackingNo().isBlank()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        String carrier =
                cmd.carrierCode() == null ? null : cmd.carrierCode().trim().toUpperCase(Locale.ROOT);
        String tracking = cmd.trackingNo().trim().toUpperCase(Locale.ROOT);
        String key = cmd.aftersaleNo() + "#SELF";
        if (s.packages.selectCount(new QueryWrapper<PackageRow>().eq("idempotency_key", key)) > 0) {
            return;
        }
        // TrackReturnCommand 不带订单号：订单与卖家取自同一售后单的退货面单；没有面单时 order_no 记售后单号、卖家按一期自营（变更 #53）；
        // 业务身份由售后在命令里带入（platform-spi #72）
        PackageRow label = s.packages.selectOne(new QueryWrapper<PackageRow>()
                .eq("biz_no", cmd.aftersaleNo())
                .eq("direction", Direction.RETURN.name())
                .last("LIMIT 1"));
        boolean reused = s.packages.selectCount(new QueryWrapper<PackageRow>()
                        .eq("carrier_code", carrier)
                        .eq("tracking_no", tracking))
                > 0;
        Instant now = s.now();
        PackageRow p = new PackageRow();
        p.id = s.ids.nextId();
        p.packageNo = s.nextPackageNo();
        p.direction = Direction.RETURN.name();
        p.bizNo = cmd.aftersaleNo();
        p.orderNo = label == null ? cmd.aftersaleNo() : label.orderNo;
        // 包裹的业务身份（变更 platform-spi #72）：售后带入原子单身份；没带时沿用同一售后单的预付面单。order_no 语义不变（#53）
        p.bizCode = !cmd.bizCode().isBlank()
                ? cmd.bizCode()
                : label == null ? FulfillmentStore.NO_BIZ_CODE : s.bizCodeOfPackage(label);
        p.seq = label == null ? 1 : label.seq + 1;
        p.sellerId = label == null ? 1L : label.sellerId;
        p.warehouseId = label == null ? 0L : label.warehouseId;
        p.carrierCode = carrier;
        p.trackingNo = reused ? null : tracking;
        p.trackingProvider = s.provider();
        p.claimedTrackingNo = reused ? tracking : null;
        p.riskFlag = reused ? "TRACKING_REUSED" : null;
        p.costAdjustment = BigDecimal.ZERO;
        p.signatureRequired = false;
        p.chargeBuyer = false;
        p.claimStatus = ClaimStatus.NONE.name();
        p.currency = SiteContext.currencyCode();
        p.status = PackageStatus.MANUAL.name();
        p.voidStatus = PackageVoidStatus.NONE.name();
        p.voidAttempts = 0;
        p.trackStatus = TrackStatus.PRE_TRANSIT.name();
        p.signatureObtained = false;
        p.deliveryPhoto = false;
        p.trackingEditCount = 0;
        p.staleAlerted = false;
        p.destZip = label == null ? null : label.destZip;
        p.idempotencyKey = key;
        p.version = 0;
        p.createdAt = FulfillmentStore.ldt(now);
        p.updatedAt = p.createdAt;
        try {
            tx.executeWithoutResult(t -> {
                s.packages.insert(p);
                if (label != null && PackageStatus.LABELED.name().equals(label.status)) {
                    // 改为自寄：预付面单不再使用，作废退费
                    voids.request(label);
                }
            });
        } catch (DuplicateKeyException e) {
            return;
        }
        if (!reused) {
            // 退货件寄件人是买家：取原订单收货人手机号后四位（顺丰查轨迹要，cn-#49）。没有预付面单时包裹 order_no 是售后单号（#53），
            // 按命令带来的原子单号取（cn-#64；否则顺丰自寄件订阅不上，首扫即退永远不触发）
            String phoneOrder = label == null && cmd.orderNo() != null ? cmd.orderNo() : p.orderNo;
            try {
                channel.subscribeTracking(
                        p.trackingProvider, carrier, tracking, s.trackingPhoneLast4(phoneOrder, p.warehouseId));
            } catch (RuntimeException e) {
                // 包裹已登记，订阅失败不影响买家提交；轨迹由轮询兜底
                log.warn(
                        "subscribe return tracking failed (poll will cover): package={} error={}",
                        p.packageNo,
                        e.getClass().getSimpleName());
            }
        }
    }

    void voidReturnLabel(String aftersaleNo) {
        tx.executeWithoutResult(t -> {
            for (PackageRow p : s.packages.selectList(new QueryWrapper<PackageRow>()
                    .eq("biz_no", aftersaleNo)
                    .eq("direction", Direction.RETURN.name())
                    .eq("status", PackageStatus.LABELED.name()))) {
                if (TrackStatus.PRE_TRANSIT.name().equals(p.trackStatus) && p.pickedUpAt == null) {
                    voids.request(p);
                }
            }
        });
    }

    void recordClaim(ClaimCommand cmd) {
        if (cmd == null
                || !FulfillmentStore.names(ClaimStatus.FILED, ClaimStatus.PAID, ClaimStatus.DENIED)
                        .contains(cmd.claimStatus())) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.claimStatusMustBeFILEDPAID"));
        }
        PackageRow p = s.pkg(cmd.packageNo());
        tx.executeWithoutResult(t -> s.packages.update(
                null,
                new UpdateWrapper<PackageRow>()
                        .set("claim_status", cmd.claimStatus())
                        .set(
                                "claim_amount",
                                cmd.claimAmount() == null
                                        ? null
                                        : cmd.claimAmount().amount())
                        .set("updated_at", s.nowLdt())
                        .eq("package_no", p.packageNo)));
    }
}
