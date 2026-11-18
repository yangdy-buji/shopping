package com.yuanyuan.plugin.taxstripe;

import static com.yuanyuan.plugin.taxstripe.StripeTaxFixtures.caGroup;
import static com.yuanyuan.plugin.taxstripe.StripeTaxFixtures.ctx;
import static com.yuanyuan.plugin.taxstripe.StripeTaxFixtures.resource;
import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.tax.TaxReversalLine;
import com.yuanyuan.spi.tax.TaxReversalRequest;
import com.yuanyuan.spi.tax.TransactionPort;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 线格式对比（平台 SPI 计划 M4 步骤 6）：总控决定 M1–M4 不保留旧实现，所以旧客户端的请求在迁移前录制一次存成 {@code stripe/wire-golden.txt}
 * （SUBMIT 计算、提交并分页取交易行、部分冲回、整笔冲回、改地址的整笔冲回），包对同样的输入发出的请求须逐项相同：方法、路径含查询串、
 * Idempotency-Key、Authorization 与表单原文（参数顺序与编码）。User-Agent 等传输层请求头不比（旧客户端与 JDK HttpClient 本来就不同）。
 */
class StripeTaxWireParityTest {

    @Test
    void requestsAreTheSameAsTheOldPlatformClient() {
        try (TaxStubServer server = new TaxStubServer()) {
            server.respondWith(r -> {
                String path = r.pathOnly();
                if (path.equals("/v1/tax/calculations")) {
                    return Response.json(resource("calculation-group-ca.json"));
                }
                if (path.endsWith("/create_from_calculation")) {
                    return Response.json(resource("transaction.json"));
                }
                if (path.endsWith("/line_items")) {
                    return Response.json(resource(
                            r.path().contains("starting_after")
                                    ? "transaction-line-items-page2.json"
                                    : "transaction-line-items-page1.json"));
                }
                return Response.json("{\"id\":\"tax_rev1\"}");
            });
            StripeTaxEngineProvider p = new StripeTaxEngineProvider();
            CallContext ctx = ctx(server.baseUrl());
            p.calculations().calculate(ctx, caGroup());
            TransactionPort tx = p.transactions().orElseThrow();
            tx.createFromCalculation(ctx, "taxcalc_1QCAgroup", "S100", "commit-taxcalc_1QCAgroup");
            tx.reverse(
                    ctx,
                    new TaxReversalRequest(
                            "tax_1QTxn",
                            "R1",
                            "reverse-R1",
                            false,
                            List.of(new TaxReversalLine("tax_li_B", "B", Money.usd("13.93"), Money.usd("1.32"))),
                            Money.usd("6.50"),
                            Money.usd("0.14")));
            tx.reverse(
                    ctx,
                    new TaxReversalRequest(
                            "tax_1QTxn", "R2", "reverse-R2", true, List.of(), Money.zero(), Money.zero()));
            tx.reverse(
                    ctx, new TaxReversalRequest("tax_1QTxn", "AC-AC1", "reverse-AC-AC1", true, List.of(), null, null));

            List<String> actual = new ArrayList<>();
            for (TaxStubServer.Request r : server.requests()) {
                actual.add("REQ " + r.method() + " " + r.path());
                actual.add("KEY " + (r.header("Idempotency-Key") == null ? "-" : r.header("Idempotency-Key")));
                actual.add("AUTH " + r.header("Authorization"));
                actual.add("BODY " + r.body());
            }
            List<String> golden = resource("wire-golden.txt")
                    .lines()
                    .filter(l -> !l.isBlank() && !l.startsWith("#"))
                    .map(l -> l.equals("BODY") ? "BODY " : l)
                    .toList();
            assertThat(actual).containsExactlyElementsOf(golden);
            assertThat(server.requests())
                    .filteredOn(r -> r.method().equals("POST"))
                    .allSatisfy(
                            r -> assertThat(r.header("Content-Type")).isEqualTo("application/x-www-form-urlencoded"));
        }
    }
}
