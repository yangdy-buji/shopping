package com.yuanyuan.plugin.paymentwechatpay;

import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.EventPage;
import com.yuanyuan.spi.payment.ReconciliationPort;
import com.yuanyuan.spi.payment.SettlementBatch;
import com.yuanyuan.spi.payment.SettlementLine;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/** 微信支付对账：取北京日账单并按 UTC 日过滤。 */
final class WechatPayReconciliation implements ReconciliationPort {

    private final WechatPayClient client;

    private final boolean combined;

    WechatPayReconciliation(WechatPayClient client) {
        this(client, false);
    }

    /** @param combined 平台商户号的账单（合单支付） */
    WechatPayReconciliation(WechatPayClient client, boolean combined) {
        this.client = client;
        this.combined = combined;
    }

    /**
     * UTC 日 [day, day + 1) 跨北京日 day 与 day + 1 两份账单：都取下来，按交易时间过滤。账单在次日 10 点后生成；还没到出账时间就拿不到
     * （账单不存在 / 生成中）抛 RETRYABLE，不用不完整的明细对账；过了出账时间仍「账单不存在」视为当日无交易。
     */
    @Override
    public SettlementBatch fetchSettlement(CallContext ctx, LocalDate day) {
        Instant from = day.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant to = day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        List<SettlementLine> lines = new ArrayList<>();
        for (LocalDate billDate : List.of(day, day.plusDays(1))) {
            for (SettlementLine l : bill(ctx, billDate)) {
                if (!l.occurredAt().isBefore(from) && l.occurredAt().isBefore(to)) {
                    lines.add(l);
                }
            }
        }
        return new SettlementBatch(day, combined ? WechatEcommerceMapping.mergeCharges(lines) : lines);
    }

    private List<SettlementLine> bill(CallContext ctx, LocalDate billDate) {
        WechatPayClient.Reply r =
                client.call(ctx, "GET", "/v3/bill/tradebill?bill_date=" + billDate + "&bill_type=ALL", null, false);
        if (r.status() / 100 != 2) {
            String code = "";
            try {
                code = WechatPayPaymentProvider.JSON
                        .readTree(r.body())
                        .path("code")
                        .asString("");
            } catch (JacksonException ignored) {
                // 按状态码分类
            }
            if (r.status() == 400 && ("NO_STATEMENT_EXIST".equals(code) || "STATEMENT_CREATING".equals(code))) {
                if ("NO_STATEMENT_EXIST".equals(code) && pastReadyTime(ctx, billDate)) {
                    return List.of();
                }
                throw SpiException.retryable("wechatpay bill " + billDate + " not ready: " + code);
            }
            throw WechatPayClient.classify("tradebill", r, false);
        }
        JsonNode meta;
        try {
            meta = WechatPayPaymentProvider.JSON.readTree(r.body());
        } catch (JacksonException e) {
            throw SpiException.retryable("wechatpay tradebill returned non-json");
        }
        String url = meta.path("download_url").asString("");
        String hash = meta.path("hash_value").asString("");
        URI u = URI.create(url);
        String pathAndQuery = u.getRawPath() + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());
        WechatPayClient.Reply file = client.call(ctx, "GET", pathAndQuery, null, true);
        if (file.status() / 100 != 2) {
            throw SpiException.retryable("wechatpay bill download " + file.status());
        }
        byte[] bytes = file.body().getBytes(StandardCharsets.UTF_8);
        if (!hash.isBlank() && !hash.equalsIgnoreCase(WechatPayCrypto.sha1Hex(bytes))) {
            throw SpiException.retryable("wechatpay bill " + billDate + " hash mismatch");
        }
        try {
            return WechatPayBill.parse(file.body(), combined);
        } catch (RuntimeException e) {
            throw SpiException.retryable("wechatpay bill " + billDate + " unparsable: "
                    + e.getClass().getSimpleName());
        }
    }

    /**
     * 账单 date 在北京时间 date + 1 的 bill-ready-hour（缺省 10 点）后生成，留 30 分钟余量。有交易但还在生成时微信返回 STATEMENT_CREATING
     * （照样重试），过了这个时间仍「账单不存在」就是当日没有交易。
     */
    private boolean pastReadyTime(CallContext ctx, LocalDate billDate) {
        Instant ready = LocalDateTime.of(billDate.plusDays(1), java.time.LocalTime.MIDNIGHT)
                .plusHours(PluginSettings.longValue(ctx, "bill-ready-hour", 10))
                .plusMinutes(30)
                .atZone(WechatPayBill.BEIJING)
                .toInstant();
        return !ctx.clock().instant().isBefore(ready);
    }

    @Override
    public EventPage listEvents(CallContext ctx, Instant since) {
        throw SpiException.unsupported("wechatpay listEvents");
    }
}
