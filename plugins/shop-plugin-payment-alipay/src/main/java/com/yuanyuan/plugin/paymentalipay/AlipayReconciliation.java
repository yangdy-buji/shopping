package com.yuanyuan.plugin.paymentalipay;

import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.EventPage;
import com.yuanyuan.spi.payment.ReconciliationPort;
import com.yuanyuan.spi.payment.SettlementBatch;
import com.yuanyuan.spi.payment.SettlementLine;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.node.ObjectNode;

/** 支付宝对账：取北京日账单并按 UTC 日过滤。 */
final class AlipayReconciliation implements ReconciliationPort {

    private final AlipayClient api;

    AlipayReconciliation(AlipayClient api) {
        this.api = api;
    }

    /** UTC 日 [day, day + 1) 跨北京日 day 与 day + 1 两份账单：都取下来，按完成时间过滤（同微信支付）。 */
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
        return new SettlementBatch(day, lines);
    }

    private List<SettlementLine> bill(CallContext ctx, LocalDate billDate) {
        ObjectNode biz = AlipayPaymentProvider.JSON.createObjectNode();
        biz.put("bill_type", "trade");
        biz.put("bill_date", billDate.toString());
        AlipayClient.Reply r = api.call(ctx, "alipay.data.dataservice.bill.downloadurl.query", biz);
        if (!r.ok()) {
            if ("isp.bill_not_exist".equalsIgnoreCase(r.subCode())) {
                if (pastReadyTime(ctx, billDate)) {
                    return List.of();
                }
                throw SpiException.retryable("alipay bill " + billDate + " not ready");
            }
            throw AlipayClient.classify("bill", r, false);
        }
        String url = r.body().path("bill_download_url").asString("");
        if (url.isBlank()) {
            throw SpiException.retryable("alipay bill " + billDate + " has no download url");
        }
        byte[] zip = download(ctx, url, billDate);
        try {
            return AlipayBill.parseZip(zip);
        } catch (RuntimeException e) {
            throw SpiException.retryable(
                    "alipay bill " + billDate + " unparsable: " + e.getClass().getSimpleName());
        }
    }

    /** 下载地址是另一台主机上的临时链接（不签名），按字节取 zip。 */
    private byte[] download(CallContext ctx, String url, LocalDate billDate) {
        ctx.checkDeadline();
        HttpRequest req;
        try {
            req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMillis(PluginSettings.longValue(ctx, "read-timeout-ms", 10000)))
                    .header("User-Agent", "shop-plugin-payment-alipay")
                    .GET()
                    .build();
        } catch (IllegalArgumentException e) {
            throw SpiException.retryable("alipay bill " + billDate + " url malformed");
        }
        HttpResponse<byte[]> res;
        try {
            res = api.http(ctx).send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw SpiException.retryable("alipay bill download io error");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SpiException.retryable("alipay bill download interrupted");
        }
        if (res.statusCode() / 100 != 2) {
            throw SpiException.retryable("alipay bill download " + res.statusCode());
        }
        return res.body();
    }

    /** 账单 date 在北京时间 date + 1 的 bill-ready-hour（缺省 10 点）后可下载，留 30 分钟余量；过了仍「账单不存在」就是当日没有交易。 */
    private boolean pastReadyTime(CallContext ctx, LocalDate billDate) {
        Instant ready = LocalDateTime.of(billDate.plusDays(1), LocalTime.MIDNIGHT)
                .plusHours(PluginSettings.longValue(ctx, "bill-ready-hour", 10))
                .plusMinutes(30)
                .atZone(AlipayBill.BEIJING)
                .toInstant();
        return !ctx.clock().instant().isBefore(ready);
    }

    @Override
    public EventPage listEvents(CallContext ctx, Instant since) {
        throw SpiException.unsupported("alipay listEvents");
    }
}
