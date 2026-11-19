package com.yuanyuan.plugin.supplycj;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.supply.AdapterState;
import com.yuanyuan.spi.supply.PaymentOutcome;
import com.yuanyuan.spi.supply.PurchaseOrderRequest;
import com.yuanyuan.spi.supply.RejectReasonCode;
import com.yuanyuan.spi.supply.SubmitOutcome;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** 下单四步的断点续传（卡 S5 验收「CjSubmitFlowTest」）。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CjSubmitFlowTest {

    final CjStubServer stub = new CjStubServer();
    final CjSupplierProvider provider = new CjSupplierProvider();

    @AfterAll
    void close() {
        stub.close();
    }

    String no() {
        return "PO-FLOW-" + UUID.randomUUID().toString().substring(0, 8);
    }

    record Step(String cp, SubmitOutcome outcome) {}

    /** 从给定状态续传到 InProgress 之外，记下每一步的 checkpoint。 */
    List<Step> run(CallContext ctx, PurchaseOrderRequest req, AdapterState from) {
        List<Step> steps = new ArrayList<>();
        AdapterState st = from;
        for (int i = 0; i < 10; i++) {
            SubmitOutcome o = provider.orders().submit(ctx, req, st);
            steps.add(new Step(CjState.of(o.state()).cp(), o));
            if (o.settled()) {
                return steps;
            }
            st = o.state();
        }
        throw new AssertionError("not settled");
    }

    @Test
    void eachCheckpointIssuesOneCallAndResumesWithOnlyTheRemainingSteps() {
        CallContext ctx = CjTestContexts.ctx(stub);
        PurchaseOrderRequest req = CjTestContexts.po(no(), "V-1");
        stub.server.clear();
        List<Step> steps = run(ctx, req, AdapterState.EMPTY);
        assertThat(steps).extracting(Step::cp).containsExactly("CREATED", "IN_CART", "CONFIRMED", "PARENT_READY");
        assertThat(steps.getLast().outcome()).isInstanceOf(SubmitOutcome.AwaitingPayment.class);
        SubmitOutcome.AwaitingPayment a =
                (SubmitOutcome.AwaitingPayment) steps.getLast().outcome();
        assertThat(a.payable().amount()).isEqualByComparingTo("12.20");
        assertThat(stub.count("createOrderV3")).isEqualTo(1);

        // 中断在 IN_CART：续传只调确认与父单
        AdapterState inCart = steps.get(1).outcome().state();
        stub.server.clear();
        List<Step> resumed = run(ctx, req, inCart);
        assertThat(resumed).extracting(Step::cp).containsExactly("CONFIRMED", "PARENT_READY");
        assertThat(stub.count("createOrderV3")).isZero();
        assertThat(stub.count("addCart")).isZero();

        // 付款后从 PARENT_READY 续传：受理，成本 = 货款 + 运费
        PaymentOutcome paid =
                provider.payment().orElseThrow().pay(ctx, a.ref(), a.payable(), req.purchaseOrderNo() + ":pay");
        assertThat(paid.result()).isEqualTo(PaymentOutcome.Result.PAID);
        SubmitOutcome accepted = provider.orders().submit(ctx, req, a.state());
        assertThat(accepted).isInstanceOf(SubmitOutcome.Accepted.class);
        var cost = ((SubmitOutcome.Accepted) accepted).cost();
        assertThat(cost.goods().amount()).isEqualByComparingTo("9.00");
        assertThat(cost.shipping().amount()).isEqualByComparingTo("3.20");
        assertThat(cost.total().amount()).isEqualByComparingTo("12.20");
        assertThat(cost.lines())
                .singleElement()
                .satisfies(l -> assertThat(l.lineNo()).isEqualTo("1"));
    }

    @Test
    void orderCodeExistAdoptsTheEchoedOrder() {
        CallContext ctx = CjTestContexts.ctx(stub);
        PurchaseOrderRequest req = CjTestContexts.po(no(), "V-2");
        SubmitOutcome first = provider.orders().submit(ctx, req, AdapterState.EMPTY);
        String id = CjState.of(first.state()).cjOrderId();
        // 状态丢了，从头再提：CJ 回 ORDER_CODE_EXIST，采用回显的订单继续
        List<Step> again = run(ctx, req, AdapterState.EMPTY);
        assertThat(again.getFirst().cp()).isEqualTo("ECHO");
        assertThat(again.get(1).cp()).isEqualTo("CREATED");
        assertThat(((SubmitOutcome.AwaitingPayment) again.getLast().outcome())
                        .ref()
                        .supplierOrderId())
                .isEqualTo(id);
        assertThat(stub.orderIds().stream()
                        .filter(x ->
                                stub.orders.get(x).get("orderNum").asString().equals(req.purchaseOrderNo())))
                .hasSize(1);
    }

    @Test
    void echoOfACancelledOrderIsRejected() {
        CallContext ctx = CjTestContexts.ctx(stub);
        PurchaseOrderRequest req = CjTestContexts.po(no(), "V-3");
        SubmitOutcome first = provider.orders().submit(ctx, req, AdapterState.EMPTY);
        stub.orders.get(CjState.of(first.state()).cjOrderId()).put("orderStatus", "CANCELLED");
        List<Step> again = run(ctx, req, AdapterState.EMPTY);
        SubmitOutcome.Rejected r = (SubmitOutcome.Rejected) again.getLast().outcome();
        assertThat(r.reason().code()).isEqualTo(RejectReasonCode.OTHER);
        assertThat(r.reason().rawCode()).isEqualTo("ORDER_CODE_EXIST_CANCELLED");
    }

    @Test
    void outOfStockInterceptionRejectsAndDeletesTheCjOrder() {
        CallContext ctx = CjTestContexts.ctx(stub);
        PurchaseOrderRequest req = CjTestContexts.po(no(), "OOS-1");
        List<Step> steps = run(ctx, req, AdapterState.EMPTY);
        SubmitOutcome.Rejected r = (SubmitOutcome.Rejected) steps.getLast().outcome();
        assertThat(r.reason().code()).isEqualTo(RejectReasonCode.OUT_OF_STOCK);
        String id = CjState.of(r.state()).cjOrderId();
        assertThat(stub.orders.get(id).get("orderStatus").asString()).isEqualTo("CANCELLED");
    }

    @Test
    void storeAbnormalInterceptionWaitsForRetryThenResolvesAndContinues() {
        CallContext ctx = CjTestContexts.ctx(stub);
        PurchaseOrderRequest req = CjTestContexts.po(no(), "BLOCK-1");
        List<Step> steps = run(ctx, req, AdapterState.EMPTY);
        SubmitOutcome.NeedsAction n =
                (SubmitOutcome.NeedsAction) steps.getLast().outcome();
        assertThat(CjState.of(n.state()).cp()).isEqualTo("INTERCEPTED");
        assertThat(n.reasons()).extracting(i -> i.code()).contains("121", "STORE_ABNORMAL");
        // 工单「重试」：核心带原状态续传 → resolve → 回到 CREATED 继续加购
        stub.server.clear();
        List<Step> resumed = run(ctx, req, n.state());
        assertThat(resumed.getFirst().cp()).isEqualTo("CREATED");
        assertThat(resumed.getLast().outcome()).isInstanceOf(SubmitOutcome.AwaitingPayment.class);
        assertThat(stub.count("storeAbnormal/resolve")).isEqualTo(1);
        assertThat(stub.count("createOrderV3")).isZero();
    }

    @Test
    void withoutAConfiguredLogisticTheCheapestFastEnoughQuoteIsChosenFirst() {
        CallContext ctx = CjTestContexts.ctx(stub, "logistic-name", null);
        PurchaseOrderRequest req = CjTestContexts.po(no(), "V-4");
        SubmitOutcome first = provider.orders().submit(ctx, req, AdapterState.EMPTY);
        CjState st = CjState.of(first.state());
        assertThat(st.cp()).isEqualTo("NEW");
        assertThat(st.logisticName()).isEqualTo("CJPacket US");
        SubmitOutcome second = provider.orders().submit(ctx, req, first.state());
        assertThat(CjState.of(second.state()).cp()).isEqualTo("CREATED");
    }
}
