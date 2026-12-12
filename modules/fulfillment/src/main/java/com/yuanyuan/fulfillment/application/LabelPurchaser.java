package com.yuanyuan.fulfillment.application;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentResult;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.RateQuote;
import com.yuanyuan.channel.logistics.api.ShipmentDirection;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.LabelFailReason;
import com.yuanyuan.fulfillment.domain.LabelFailures;
import com.yuanyuan.fulfillment.domain.ParcelEstimator;
import com.yuanyuan.fulfillment.domain.ShipRules;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 买一张面单（正向与退货共用，不含任何数据库事务）：估算包裹 → 按 shipping_rule 选候选服务 → 渠道询价 → 选定报价 → 购买（幂等键 bizNo#seq）。
 * 提供方是本站的（{@link FulfillmentStore#provider()}）；不能询价的提供方（中国站快递鸟，cn-#34）只用规则做重量、尺寸、危险品限制，
 * 不比价、不按候选服务过滤，直接购买（快递公司由连接决定，运费按月结账单）。
 * 签名件：任一行实付 ≥ 签名阈值（默认 $500）；保价：包裹价值 > 保价阈值（默认 $100）时按包裹价值购买（sys_config fulfillment.signature-threshold /
 * fulfillment.insurance-threshold）。返回失败原因而不是抛异常，便于自动打单分类重试。
 */
@Component
class LabelPurchaser {

    private final FulfillmentStore s;
    private final ChannelLogisticsApi channel;

    LabelPurchaser(FulfillmentStore s, ChannelLogisticsApi channel) {
        this.s = s;
        this.channel = channel;
    }

    record Request(
            long sellerId,
            String direction,
            String bizNo,
            String idempotencyKey,
            ChannelLogisticsApi.PostalAddress from,
            ChannelLogisticsApi.PostalAddress to,
            List<ParcelEstimator.Line> lines,
            String hazmatClass,
            BigDecimal maxLineAmount,
            BigDecimal packageValue,
            String packagingOverride,
            BigDecimal weightOverrideOz,
            String remark,
            boolean poBox) {}

    record Outcome(
            CreateShipmentResult result,
            ParcelEstimator.Parcel parcel,
            RateQuote quote,
            boolean signature,
            BigDecimal insuredValue,
            LabelFailReason failure,
            String provider) {

        boolean ok() {
            return failure == null;
        }

        static Outcome fail(LabelFailReason r) {
            return new Outcome(null, null, null, false, null, r, null);
        }
    }

    /**
     * 买面单（失败不抛异常，返回失败原因）：估算包裹尺寸重量，按配送规则（方向、重量、尺寸、地址类型、危险品）匹配候选服务；
     * 货值达到签收阈值的要签收，超过保价阈值的按包裹货值保价（阈值见运行参数 fulfillment.signature-threshold / insurance-threshold）。
     * 物流提供方能询价的先询价，按规则选价后买对应的价；不能询价的直接按候选服务下单。渠道拒绝按拒绝原因归类，其余渠道错误记 PROVIDER_ERROR。
     */
    Outcome buy(Request r) {
        ParcelEstimator.Result est = ParcelEstimator.estimate(
                r.lines(), s.presets(r.sellerId()), r.packagingOverride(), r.weightOverrideOz());
        if (!est.ok()) {
            return Outcome.fail(est.failure());
        }
        ParcelEstimator.Parcel parcel = est.parcel();
        String addressType =
                r.poBox() ? "PO_BOX" : Boolean.FALSE.equals(r.to().residential()) ? "COMMERCIAL" : "RESIDENTIAL";
        Optional<ShipRules.Rule> rule = ShipRules.match(
                s.rules(r.sellerId()),
                r.direction(),
                parcel.weightOz(),
                parcel.lengthIn(),
                parcel.widthIn(),
                parcel.heightIn(),
                addressType,
                r.hazmatClass());
        if (rule.isEmpty()) {
            return Outcome.fail(r.hazmatClass() != null ? LabelFailReason.RESTRICTED : LabelFailReason.NO_RATE);
        }
        String provider = s.provider();
        boolean rated;
        try {
            rated = channel.quotes(provider);
        } catch (RuntimeException e) {
            return Outcome.fail(LabelFailReason.PROVIDER_ERROR);
        }
        List<String> candidates = ShipRules.candidates(rule.get(), r.poBox());
        if (rated && candidates.isEmpty()) {
            return Outcome.fail(LabelFailReason.RESTRICTED);
        }
        BigDecimal signatureThreshold = new BigDecimal(s.config.getString("fulfillment.signature-threshold", "500"));
        BigDecimal insuranceThreshold = new BigDecimal(s.config.getString("fulfillment.insurance-threshold", "100"));
        boolean signature = r.maxLineAmount() != null && r.maxLineAmount().compareTo(signatureThreshold) >= 0;
        BigDecimal insured = r.packageValue() != null && r.packageValue().compareTo(insuranceThreshold) > 0
                ? r.packageValue()
                : null;
        ChannelLogisticsApi.ShipmentDraft draft = new ChannelLogisticsApi.ShipmentDraft(
                r.from(),
                r.to(),
                new ChannelLogisticsApi.Parcel(
                        parcel.weightOz(),
                        parcel.lengthIn(),
                        parcel.widthIn(),
                        parcel.heightIn(),
                        parcel.packagingCode()),
                Direction.RETURN.name().equals(r.direction()) ? ShipmentDirection.RETURN : ShipmentDirection.OUTBOUND,
                candidates,
                new ChannelLogisticsApi.ShipmentOptions(
                        signature,
                        insured == null ? null : Money.of(insured, SiteContext.currency()),
                        r.hazmatClass(),
                        r.poBox(),
                        r.remark()));
        try {
            if (!rated) {
                CreateShipmentResult bought = channel.createShipment(
                        provider,
                        new ChannelLogisticsApi.CreateShipmentCommand(
                                r.idempotencyKey(), draft, null, "PDF", r.bizNo()));
                return new Outcome(bought, parcel, null, signature, insured, null, provider);
            }
            List<RateQuote> quotes = channel.quote(provider, draft);
            Optional<ShipRules.Quote> chosen = ShipRules.choose(
                    rule.get(),
                    candidates,
                    quotes.stream()
                            .map(q -> new ShipRules.Quote(
                                    q.rateId(),
                                    q.carrierCode(),
                                    q.serviceLevel(),
                                    q.rate().amount(),
                                    q.estDays()))
                            .toList());
            if (chosen.isEmpty()) {
                return Outcome.fail(LabelFailReason.NO_RATE);
            }
            RateQuote quote = quotes.stream()
                    .filter(q -> q.rateId().equals(chosen.get().rateId()))
                    .findFirst()
                    .orElseThrow();
            CreateShipmentResult bought = channel.createShipment(
                    provider,
                    new ChannelLogisticsApi.CreateShipmentCommand(
                            r.idempotencyKey(), draft, quote.rateId(), "PDF", r.bizNo()));
            return new Outcome(bought, parcel, quote, signature, insured, null, provider);
        } catch (BizException e) {
            if ("CHANNEL_LOGISTICS_LABEL_REJECTED".equals(e.code())) {
                Object reason = e.details() == null ? null : e.details().get("reason");
                return Outcome.fail(LabelFailures.fromChannelReason(reason == null ? null : reason.toString()));
            }
            return Outcome.fail(LabelFailReason.PROVIDER_ERROR);
        }
    }
}
