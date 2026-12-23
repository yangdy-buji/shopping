package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.api.FulfillmentApi.UpdateReceiverCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.UpdateReceiverResult;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import com.yuanyuan.fulfillment.infrastructure.ReceiverChangeMapper;
import com.yuanyuan.fulfillment.infrastructure.ReceiverChangeRow;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

/** 交易改地址：可改判定与收件人更新（从 {@link DeliveryControl} 拆出，iteration-5 #886；事务在 DeliveryControl 的入口方法上）。 */
@Component
class ReceiverUpdates {

    private final FulfillmentStore s;
    private final VoidService voids;
    private final ReceiverChangeMapper changes;
    private final AddressVerifier verifier;
    private final WorkOrderScheduling workOrderScheduling;
    private final DropshipSupply dropship;
    private final DeliverySettler settler;

    ReceiverUpdates(
            FulfillmentStore s,
            VoidService voids,
            ReceiverChangeMapper changes,
            AddressVerifier verifier,
            WorkOrderScheduling workOrderScheduling,
            DropshipSupply dropship,
            DeliverySettler settler) {
        this.s = s;
        this.voids = voids;
        this.changes = changes;
        this.verifier = verifier;
        this.workOrderScheduling = workOrderScheduling;
        this.dropship = dropship;
        this.settler = settler;
    }

    static final Set<String> MODIFIABLE = FulfillmentStore.names(
            DeliveryStatus.PENDING_LABEL,
            DeliveryStatus.LABELED,
            DeliveryStatus.PENDING_SELLER_SHIP,
            DeliveryStatus.PENDING_PROVIDER_PICKUP);

    boolean modifiable(String orderNo) {
        for (DeliveryOrderRow d : s.deliveriesOf(orderNo)) {
            if (!"NORMAL".equals(d.deliveryType)
                    || DeliveryStatus.INTERCEPTED.name().equals(d.status)
                    || DeliveryStatus.CANCELLED.name().equals(d.status)) {
                continue;
            }
            if (!MODIFIABLE.contains(d.status)) {
                return false;
            }
            boolean outbound = s.packagesOf(d.deliveryNo).stream()
                    .anyMatch(p -> PackageStatus.OUTBOUND.name().equals(p.status) || p.handoverBatchNo != null);
            if (outbound) {
                return false;
            }
            // 直发已交接：供应商已提交且不支持提交后改址时不可改（平台 SPI S6）
            if (SupplierShipMode.handedOff(d) && !dropship.addressUpdatable(d)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 交易改地址（变更 iteration-3 #10 的 updateReceiver）：全部未终结发货单以 address_version = expectedVersion 且未出库为条件更新收件信息；
     * 已打单的作废面单并回到待打单（auto_label_at = 现在，按新地址立即重打）；riskHold 加风控暂停。幂等键 changeNo + deliveryNo。
     */
    UpdateReceiverResult updateReceiver(UpdateReceiverCommand cmd) {
        if (cmd == null || cmd.changeNo() == null || cmd.orderNo() == null || cmd.shipTo() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        // 地址校验是外部调用，放在加锁之前（本方法在交易改地址的事务内被调用）
        boolean undeliverable = undeliverable(cmd.shipTo());
        // 直发已交接的发货单先同步改供应链（供应商调用在独立事务里、加行锁之前，平台 SPI S6）；已提交且不能改的整单失败
        String supplierFail = undeliverable ? null : updateSupplierShipTo(cmd);
        if (supplierFail != null) {
            return new UpdateReceiverResult(false, supplierFail, List.of());
        }
        List<DeliveryOrderRow> ds = s.deliveriesOf(cmd.orderNo()).stream()
                .filter(d -> "NORMAL".equals(d.deliveryType))
                .filter(d -> !DeliveryStatus.INTERCEPTED.name().equals(d.status)
                        && !DeliveryStatus.CANCELLED.name().equals(d.status))
                .map(d -> s.deliveryForUpdate(d.deliveryNo))
                .toList();
        boolean replay = !ds.isEmpty()
                && ds.stream()
                        .allMatch(d -> changes.selectCount(new QueryWrapper<ReceiverChangeRow>()
                                        .eq("change_no", cmd.changeNo())
                                        .eq("delivery_no", d.deliveryNo))
                                > 0);
        if (replay) {
            return new UpdateReceiverResult(true, null, List.of());
        }
        for (DeliveryOrderRow d : ds) {
            if (!MODIFIABLE.contains(d.status)
                    || s.packagesOf(d.deliveryNo).stream()
                            .anyMatch(p -> PackageStatus.OUTBOUND.name().equals(p.status))) {
                return new UpdateReceiverResult(false, "OUTBOUND", List.of());
            }
            if (d.addressVersion != cmd.expectedVersion()) {
                return new UpdateReceiverResult(false, "VERSION_MISMATCH", List.of());
            }
        }
        if (undeliverable) {
            return new UpdateReceiverResult(false, "UNDELIVERABLE", List.of());
        }
        List<String> relabeled = new ArrayList<>();
        for (DeliveryOrderRow d : ds) {
            if (applyReceiver(d, cmd)) {
                relabeled.add(d.deliveryNo);
            }
        }
        // 上门服务地址随之更新；邮编变化且已约时段的回到待预约（专题“交易状态机与钱货一致性”§8.3）
        if (!ds.isEmpty()) {
            workOrderScheduling.updateAddress(
                    cmd.orderNo(),
                    cmd.shipTo(),
                    s.decrypt(ds.getFirst().receiverSnapshot).email());
        }
        return new UpdateReceiverResult(true, null, relabeled);
    }

    /**
     * 直发改址（S6 步骤 4）：已交接的直发发货单在通过与自营相同的前置校验（可改状态、未出库、版本一致、不是重放）后调供应链 updateShipTo；
     * 未交接的只改发货单（交接时把新地址带给供应链）。返回失败原因（SUPPLIER_SUBMITTED 等），null 表示继续。前置校验不过的交给下面的现有逻辑返回原因。
     */
    private String updateSupplierShipTo(UpdateReceiverCommand cmd) {
        for (DeliveryOrderRow d : s.deliveriesOf(cmd.orderNo())) {
            if (!"NORMAL".equals(d.deliveryType)
                    || !SupplierShipMode.handedOff(d)
                    || !MODIFIABLE.contains(d.status)
                    || d.addressVersion != cmd.expectedVersion()
                    || s.packagesOf(d.deliveryNo).stream()
                            .anyMatch(p -> PackageStatus.OUTBOUND.name().equals(p.status))
                    || changes.selectCount(new QueryWrapper<ReceiverChangeRow>()
                                    .eq("change_no", cmd.changeNo())
                                    .eq("delivery_no", d.deliveryNo))
                            > 0) {
                continue;
            }
            String reason = dropship.updateShipTo(cmd.changeNo(), d, cmd.shipTo());
            if (reason != null) {
                return reason;
            }
        }
        return null;
    }

    /**
     * 一张发货单换收件人：已打单的作废面单并回到待打单（按新地址立即重打），打单异常的重新进入自动打单；
     * 条件更新（address_version = expectedVersion 且仍可改）影响 0 行即并发冲突。返回是否需要重新打单。
     */
    private boolean applyReceiver(DeliveryOrderRow d, UpdateReceiverCommand cmd) {
        String email = s.decrypt(d.receiverSnapshot).email();
        boolean wasLabeled = DeliveryStatus.LABELED.name().equals(d.status);
        if (wasLabeled) {
            for (PackageRow p : s.packagesOf(d.deliveryNo)) {
                if (PackageStatus.LABELED.name().equals(p.status)) {
                    voids.request(p);
                }
            }
        }
        UpdateWrapper<DeliveryOrderRow> u =
                new UpdateWrapper<DeliveryOrderRow>().set("receiver_snapshot", s.encrypt(cmd.shipTo(), email));
        FulfillmentStore.ReceiverColumns.of(cmd.shipTo()).applyTo(u);
        u.set("address_version", cmd.newVersion())
                .set("address_changed", 1)
                .set("updated_at", s.nowLdt())
                .setSql("version = version + 1")
                .eq("delivery_no", d.deliveryNo)
                .eq("address_version", cmd.expectedVersion())
                .in("status", MODIFIABLE);
        if (cmd.riskHold()) {
            u.set("risk_hold", 1);
        }
        if (wasLabeled) {
            u.set("status", DeliveryStatus.PENDING_LABEL.name())
                    .set("label_attempts", 0)
                    .set("label_fail_reason", null)
                    .set("label_fail_detail", null)
                    .set("auto_label_at", settler.relabelAt(d));
        } else if (DeliveryStatus.PENDING_LABEL.name().equals(d.status) && d.labelFailReason != null) {
            // 打单异常（如地址无效）的发货单按新地址重新进入自动打单
            u.set("label_attempts", 0)
                    .set("label_fail_reason", null)
                    .set("label_fail_detail", null)
                    .set("auto_label_at", settler.relabelAt(d));
        }
        if (s.deliveries.update(null, u) == 0) {
            throw new BizException(
                    FulfillmentError.FUL_STATE_INVALID,
                    MessageText.variant(FulfillmentError.FUL_STATE_INVALID, "shipmentChangedConcurrently"));
        }
        ReceiverChangeRow r = new ReceiverChangeRow();
        r.changeNo = cmd.changeNo();
        r.deliveryNo = d.deliveryNo;
        r.newVersion = cmd.newVersion();
        r.createdAt = s.nowLdt();
        try {
            changes.insert(r);
        } catch (DuplicateKeyException ignored) {
            // 同一 changeNo 重放
        }
        return wasLabeled;
    }

    private boolean undeliverable(PostalAddressDto a) {
        try {
            AddressVerifier.Verification v = verifier.verify(new AddressVerifier.AddressInput(
                    a.name(), a.phone(), a.street1(), a.street2(), a.city(), a.state(), a.zip(), a.country()));
            return !v.deliverable() || v.military();
        } catch (BizException e) {
            return false;
        }
    }
}
