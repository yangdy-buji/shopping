package com.yuanyuan.channel.payment.application;

import com.yuanyuan.channel.payment.api.CaptureMode;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelCardChecks;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelConfirmCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelCreatePaymentCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelEventView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeEvidenceCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeFundsView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.FrontAction;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.PaymentMethodPreview;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementBatchView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementLineView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.WalletOrderCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.WalletOrderView;
import com.yuanyuan.channel.payment.api.ChannelStatus;
import com.yuanyuan.channel.payment.api.FailReason;
import com.yuanyuan.channel.payment.api.PaymentMethodType;
import com.yuanyuan.channel.payment.api.RefundChannelStatus;
import com.yuanyuan.channel.payment.api.SetupFutureUsage;
import com.yuanyuan.channel.payment.api.StandardEventType;
import com.yuanyuan.channel.payment.domain.PaymentProvider.ParsedWebhook;
import com.yuanyuan.spi.payment.CardChecks;
import com.yuanyuan.spi.payment.ConfirmRequest;
import com.yuanyuan.spi.payment.CreatePaymentRequest;
import com.yuanyuan.spi.payment.DisputeDetails;
import com.yuanyuan.spi.payment.DisputeEvidence;
import com.yuanyuan.spi.payment.DisputeFunds;
import com.yuanyuan.spi.payment.EventType;
import com.yuanyuan.spi.payment.MethodPreview;
import com.yuanyuan.spi.payment.MethodType;
import com.yuanyuan.spi.payment.PaymentDetails;
import com.yuanyuan.spi.payment.PaymentEvent;
import com.yuanyuan.spi.payment.PaymentOutcome;
import com.yuanyuan.spi.payment.RefundOutcome;
import com.yuanyuan.spi.payment.RefundRequest;
import com.yuanyuan.spi.payment.SettlementBatch;
import com.yuanyuan.spi.payment.SettlementLine;
import com.yuanyuan.spi.payment.WalletOrder;
import com.yuanyuan.spi.payment.WalletOrderRequest;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** 平台 DTO（{@code ChannelPaymentApi} 的 record）与支付契约标准模型互转（平台 SPI 计划 M5）。枚举按同名常量转换。 */
final class PaymentSpiMappings {

    private PaymentSpiMappings() {}

    static <E extends Enum<E>> E en(Enum<?> v, Class<E> type) {
        return v == null ? null : Enum.valueOf(type, v.name());
    }

    // ---------------------------------------------------------------- 请求

    static CreatePaymentRequest create(ChannelCreatePaymentCommand c) {
        Set<MethodType> methods = c.allowedMethods() == null
                ? null
                : c.allowedMethods().stream()
                        .map(m -> en(m, MethodType.class))
                        .collect(Collectors.toCollection(() -> EnumSet.noneOf(MethodType.class)));
        return new CreatePaymentRequest(
                c.txnNo(),
                c.payNo(),
                c.amount(),
                methods,
                c.channelCustomerId(),
                c.channelPaymentMethodId(),
                en(c.setupFutureUsage(), com.yuanyuan.spi.payment.SetupFutureUsage.class),
                en(c.captureMode(), com.yuanyuan.spi.payment.CaptureMode.class),
                c.statementDescriptor(),
                c.transferGroup(),
                c.metadata(),
                c.payerOpenId(),
                c.clientType(),
                c.payerClientIp(),
                c.splits().stream()
                        .map(x -> new com.yuanyuan.spi.payment.PaymentSplit(
                                x.splitNo(), x.channelAccountId(), x.amount(), x.subsidy()))
                        .toList());
    }

    static com.yuanyuan.spi.payment.SplitRef split(ChannelPaymentApi.SplitKey k) {
        return k == null
                ? null
                : new com.yuanyuan.spi.payment.SplitRef(k.channelPaymentId(), k.splitNo(), k.channelAccountId());
    }

    static ConfirmRequest confirm(ChannelConfirmCommand c) {
        return new ConfirmRequest(c.txnNo(), c.channelPaymentId(), c.confirmationToken());
    }

    static RefundRequest refund(ChannelRefundCommand c) {
        return new RefundRequest(
                c.attemptNo(),
                c.refundNo(),
                c.channelPaymentId(),
                c.channelChargeId(),
                c.amount(),
                c.reason(),
                c.metadata(),
                split(c.split()));
    }

    static DisputeEvidence evidence(DisputeEvidenceCommand c) {
        return new DisputeEvidence(c.channelDisputeId(), c.idempotencyKey(), c.fields(), c.submit());
    }

    static WalletOrderRequest walletOrder(WalletOrderCommand c) {
        return new WalletOrderRequest(
                c.requestId(), c.amount(), c.payerBinding(), c.description(), c.returnUrl(), c.cancelUrl());
    }

    // ---------------------------------------------------------------- 结果

    static ChannelPaymentResult payment(PaymentOutcome o) {
        return payment(o, null);
    }

    static ChannelPaymentResult payment(PaymentOutcome o, String connectionId) {
        com.yuanyuan.spi.payment.FrontAction fa = o.frontAction();
        return new ChannelPaymentResult(
                o.channelPaymentId(),
                en(o.status(), ChannelStatus.class),
                fa == null ? null : new FrontAction(en(fa.type(), FrontAction.Type.class), fa.value()),
                o.channelFailCode(),
                en(o.failReason(), FailReason.class),
                connectionId);
    }

    static PaymentMethodPreview preview(MethodPreview p) {
        return p == null
                ? null
                : new PaymentMethodPreview(
                        p.channelPaymentMethodId(),
                        en(p.method(), PaymentMethodType.class),
                        p.fingerprint(),
                        p.brand(),
                        p.last4(),
                        p.expMonth(),
                        p.expYear(),
                        p.country());
    }

    static ChannelPaymentQueryResult query(PaymentDetails d) {
        return new ChannelPaymentQueryResult(
                d.channelPaymentId(),
                en(d.status(), ChannelStatus.class),
                d.amount(),
                d.amountReceived(),
                d.channelChargeId(),
                d.balanceTxnId(),
                d.channelFailCode(),
                en(d.failReason(), FailReason.class),
                preview(d.paymentMethod()),
                d.fee(),
                d.channelCustomerId(),
                cardChecks(d.cardChecks()));
    }

    /** 卡校验结果（变更 iteration-5 #805）：枚举转名称；全空视为没有。 */
    static ChannelCardChecks cardChecks(CardChecks c) {
        if (c == null || c.isEmpty()) {
            return null;
        }
        return new ChannelCardChecks(
                name(c.avs()),
                name(c.addressLine()),
                name(c.postalCode()),
                c.avsRaw(),
                name(c.cvc()),
                c.cvcRaw(),
                name(c.threeDs()),
                c.liabilityShift(),
                c.threeDsVersion(),
                c.threeDsRaw(),
                c.riskLevel(),
                c.riskScore());
    }

    private static String name(Enum<?> e) {
        return e == null ? null : e.name();
    }

    static ChannelRefundResult refundResult(RefundOutcome o) {
        return new ChannelRefundResult(
                o.channelRefundId(), en(o.status(), RefundChannelStatus.class), o.amount(), o.channelFailCode());
    }

    static DisputeQueryResult dispute(DisputeDetails d) {
        return new DisputeQueryResult(
                d.channelDisputeId(),
                d.channelChargeId(),
                d.channelPaymentId(),
                d.status(),
                d.amount(),
                d.reason(),
                d.evidenceDueBy(),
                funds(d.funds()));
    }

    static List<DisputeFundsView> funds(List<DisputeFunds> funds) {
        return funds == null
                ? List.of()
                : funds.stream()
                        .map(f -> new DisputeFundsView(f.balanceTxnId(), f.amount(), f.fee()))
                        .toList();
    }

    static SettlementBatchView settlement(String provider, SettlementBatch b) {
        return new SettlementBatchView(
                provider,
                b.day(),
                b.lines().stream().map(PaymentSpiMappings::line).toList());
    }

    static SettlementLineView line(SettlementLine l) {
        return new SettlementLineView(
                l.channelRef(),
                l.balanceTxnId(),
                l.type(),
                l.gross(),
                l.fee(),
                l.net(),
                l.occurredAt(),
                l.reportingCategory(),
                l.channelPaymentId());
    }

    static ChannelEventView event(String provider, PaymentEvent e) {
        return e == null
                ? null
                : new ChannelEventView(
                        provider,
                        e.eventId(),
                        en(e.type(), StandardEventType.class),
                        e.rawType(),
                        e.channelPaymentId(),
                        e.channelChargeId(),
                        e.channelRefundId(),
                        e.channelDisputeId(),
                        e.balanceTxnId(),
                        e.amount(),
                        e.fee(),
                        e.channelFailCode(),
                        en(e.failReason(), FailReason.class),
                        e.occurredAt(),
                        e.disputeStatus(),
                        e.disputeReason(),
                        e.evidenceDueBy(),
                        e.warningId(),
                        e.fraudType(),
                        funds(e.disputeFunds()));
    }

    static ParsedWebhook webhook(String provider, com.yuanyuan.spi.payment.ParsedWebhook w) {
        return new ParsedWebhook(w.channelEventId(), w.rawType(), event(provider, w.event()), w.ackBody());
    }

    static WalletOrderView walletOrder(String provider, WalletOrder o) {
        return walletOrder(provider, o, null);
    }

    static WalletOrderView walletOrder(String provider, WalletOrder o, String connectionId) {
        return new WalletOrderView(
                provider,
                o.channelOrderId(),
                o.status(),
                o.approved(),
                o.amount(),
                o.payerBinding(),
                o.approveUrl(),
                preview(o.payer()),
                connectionId);
    }

    /** 枚举常量逐一同名（契约与平台各一份），供测试核对。 */
    static boolean enumsAligned() {
        return names(PaymentMethodType.class).equals(names(MethodType.class))
                && names(ChannelStatus.class).equals(names(com.yuanyuan.spi.payment.PaymentStatus.class))
                && names(FailReason.class).equals(names(com.yuanyuan.spi.payment.FailReason.class))
                && names(RefundChannelStatus.class).equals(names(com.yuanyuan.spi.payment.RefundStatus.class))
                && names(StandardEventType.class).equals(names(EventType.class))
                && names(SetupFutureUsage.class).equals(names(com.yuanyuan.spi.payment.SetupFutureUsage.class))
                && names(CaptureMode.class).equals(names(com.yuanyuan.spi.payment.CaptureMode.class))
                && names(FrontAction.Type.class).equals(names(com.yuanyuan.spi.payment.FrontAction.Type.class));
    }

    private static <E extends Enum<E>> List<String> names(Class<E> type) {
        return java.util.Arrays.stream(type.getEnumConstants()).map(Enum::name).toList();
    }

    /** 发货信息上传（cn-#36）：物流方式按名称映射，未知按快递。 */
    static com.yuanyuan.spi.payment.ShippingInfoRequest shippingInfo(
            com.yuanyuan.channel.payment.api.ChannelPaymentApi.ShippingUploadCommand cmd) {
        com.yuanyuan.spi.payment.ShippingInfoRequest.LogisticsType type;
        try {
            type = com.yuanyuan.spi.payment.ShippingInfoRequest.LogisticsType.valueOf(cmd.logisticsType());
        } catch (IllegalArgumentException | NullPointerException e) {
            type = com.yuanyuan.spi.payment.ShippingInfoRequest.LogisticsType.EXPRESS;
        }
        return new com.yuanyuan.spi.payment.ShippingInfoRequest(
                cmd.channelPaymentId(),
                cmd.payerOpenId(),
                type,
                cmd.allDelivered(),
                cmd.packages().stream()
                        .map(p -> new com.yuanyuan.spi.payment.ShippingInfoRequest.ShippingPackage(
                                p.trackingNo(), p.carrierCode(), p.itemDesc(), p.receiverContact(), p.splitNo()))
                        .toList(),
                cmd.uploadTime());
    }

    static com.yuanyuan.spi.payment.ApplymentRequest applyment(ChannelPaymentApi.ApplymentCommand c) {
        return new com.yuanyuan.spi.payment.ApplymentRequest(
                c.applymentNo(),
                c.company(),
                c.shortName(),
                new com.yuanyuan.spi.payment.ApplymentRequest.License(
                        c.licenseImage(),
                        c.licenseNumber(),
                        c.licenseName(),
                        c.licenseAddress(),
                        c.licenseFrom(),
                        c.licenseTo()),
                new com.yuanyuan.spi.payment.ApplymentRequest.LegalPerson(
                        c.personName(), c.idNumber(), c.idFrontImage(), c.idBackImage(), c.idFrom(), c.idTo()),
                new com.yuanyuan.spi.payment.ApplymentRequest.BankAccount(
                        c.corporateAccount(), c.bank(), c.branch(), c.accountName(), c.accountNumber()),
                c.contactPhone(),
                c.storeName(),
                c.storeUrl());
    }

    static ChannelPaymentApi.ApplymentView applyment(com.yuanyuan.spi.payment.ApplymentStatus a) {
        return new ChannelPaymentApi.ApplymentView(a.state().name(), a.channelAccountId(), a.actionUrl(), a.notes());
    }

    static ChannelPaymentApi.SellerAccountView sellerAccount(com.yuanyuan.spi.payment.PayoutAccount a) {
        return new ChannelPaymentApi.SellerAccountView(
                a.channelAccountId(), a.status().name(), a.requirements());
    }

    static ChannelPaymentApi.SellerTransferResult sellerTransfer(com.yuanyuan.spi.payment.PayoutResult r) {
        return new ChannelPaymentApi.SellerTransferResult(r.outcome().name(), r.channelId(), r.code());
    }
}
