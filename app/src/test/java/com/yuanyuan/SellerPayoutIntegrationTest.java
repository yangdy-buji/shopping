package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SellerTransferCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SellerTransferResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.SysConfig;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;

/** 商家收款账户与结算单转账（iteration-5 #1068）：开户、转账、被拒重试、结果未知、撤回、自动转账，直到账本与余额。 */
class SellerPayoutIntegrationTest extends SellerHttpTestBase {

    static final String OPS = "/api/admin/v1/settlement/sellers";
    static final AtomicLong SEQ = new AtomicLong(910_000);

    @Autowired
    ApplicationContext context;

    @Autowired
    SysConfig config;

    @AfterEach
    void reset() {
        channels.reset();
    }

    void entry(String seller, String income) {
        long id = SEQ.incrementAndGet();
        jdbc.sql("INSERT INTO settle_entry (id, entry_no, seller_id, order_no, parent_order_no, entry_type, biz_no,"
                        + " source_event_id, seller_income, commission, seller_amount, currency, status, settle_at,"
                        + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'SALE', ?, ?, ?, 0, ?, 'USD', 'PENDING',"
                        + " UTC_TIMESTAMP(3) - INTERVAL 1 DAY, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(id, "SE" + id, seller, "O" + id, "P" + id, "O" + id, "t" + id, income, income)
                .update();
    }

    String bill(String seller) throws Exception {
        return ok(admin.send("POST", OPS + "/" + seller + "/bills", Map.of()))
                .get("billNo")
                .asString();
    }

    JsonNode transfer(String billNo) throws Exception {
        return ok(admin.send("POST", OPS + "/bills/" + billNo + "/transfer", Map.of()));
    }

    JsonNode row(String seller, String billNo) throws Exception {
        for (JsonNode b : ok(admin.get(OPS + "/bills?sellerId=" + seller)).get("items")) {
            if (billNo.equals(b.get("billNo").asString())) {
                return b;
            }
        }
        throw new AssertionError(billNo);
    }

    void awaitPaid(String seller, String billNo) {
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() ->
                        assertThat(row(seller, billNo).get("status").asString()).isEqualTo("PAID"));
    }

    BigDecimal credit(String account) {
        return jdbc.sql("SELECT COALESCE(SUM(IF(direction = 'C', amount, -amount)), 0) FROM ledger_posting"
                        + " WHERE account_code = ?")
                .param(account)
                .query(BigDecimal.class)
                .single();
    }

    String activated(String name) throws Exception {
        String email = email("payout");
        String seller = activeSeller(name, email);
        Browser owner = login(email);
        channels.sellerAccountStatus = "ACTIVE";
        ok(owner.send("POST", SELLER + "/settlement/payout-account/onboarding", Map.of()));
        return seller;
    }

    @Test
    void sellerOpensAnAccountAndGetsPaidAndPartOfItIsTakenBack() throws Exception {
        String email = email("payout");
        String seller = activeSeller("Payout Shop", email);
        Browser owner = login(email);
        String account = SELLER + "/settlement/payout-account";
        assertThat(ok(owner.get(account)).get("status").asString()).isEqualTo("NONE");

        entry(seller, "80.00");
        String billNo = bill(seller);
        // 没开户不能转
        assertThat(admin.send("POST", OPS + "/bills/" + billNo + "/transfer", Map.of())
                        .body())
                .contains("SETTLE_PAYOUT_ACCOUNT_NOT_READY");

        channels.sellerAccountStatus = "ONBOARDING";
        assertThat(ok(owner.send("POST", account + "/onboarding", Map.of()))
                        .get("url")
                        .asString())
                .contains("acct_" + seller);
        assertThat(ok(owner.get(account)).get("status").asString()).isEqualTo("ONBOARDING");
        channels.sellerAccountStatus = "ACTIVE";
        assertThat(ok(owner.get(account)).get("status").asString()).isEqualTo("ACTIVE");

        // 平台余额不足：退回待付款并说明原因，再试成功
        List<SellerTransferCommand> sent = new ArrayList<>();
        channels.sellerTransfer = c -> {
            sent.add(c);
            return sent.size() == 1
                    ? new SellerTransferResult("INSUFFICIENT_BALANCE", null, "balance_insufficient")
                    : new SellerTransferResult("DONE", "tr_" + seller, null);
        };
        JsonNode refused = transfer(billNo);
        assertThat(refused.get("status").asString()).isEqualTo("CREATED");
        assertThat(refused.get("payoutError").asString()).isEqualTo("INSUFFICIENT_BALANCE");
        transfer(billNo);
        awaitPaid(seller, billNo);
        assertThat(sent).extracting(SellerTransferCommand::attempt).containsExactly(1, 2);
        assertThat(sent)
                .extracting(SellerTransferCommand::transferNo)
                .containsOnly(sent.getFirst().transferNo());
        assertThat(sent.getLast().amount().amount()).isEqualByComparingTo("80.00");
        assertThat(row(seller, billNo).get("payReference").asString()).isEqualTo("tr_" + seller);
        assertThat(credit("SELLER_PENDING:" + seller)).isEqualByComparingTo("-80.00");
        // 已付款的单不能再转
        assertThat(admin.send("POST", OPS + "/bills/" + billNo + "/transfer", Map.of())
                        .body())
                .contains("SETTLE_BILL_STATE");

        // 撤回：同一请求号只撤一次，超过剩余金额不行；撤回的钱抵商家欠款
        channels.sellerReversal = c -> new SellerTransferResult("DONE", "trr_" + c.reversalNo(), null);
        Map<String, Object> recover = Map.of("requestNo", "recover-" + seller, "amount", "30.00", "reason", "refund");
        for (int i = 0; i < 2; i++) {
            assertThat(ok(admin.send("POST", OPS + "/bills/" + billNo + "/recover", recover))
                            .get("status")
                            .asString())
                    .isEqualTo("DONE");
        }
        assertThat(admin.send(
                                "POST",
                                OPS + "/bills/" + billNo + "/recover",
                                Map.of("requestNo", "recover-2-" + seller, "amount", "50.01", "reason", "x"))
                        .body())
                .contains("PAY_SELLER_REVERSAL_EXCEEDS");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(
                        () -> assertThat(credit("SELLER_PENDING:" + seller)).isEqualByComparingTo("-50.00"));
        assertThat(ok(owner.get(SELLER + "/settlement/balance"))
                        .at("/due/amount")
                        .asString())
                .isEqualTo("30.00");
        JsonNode payout = ok(admin.get(OPS + "/" + seller + "/payout?refresh=true"));
        assertThat(payout.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(payout.get("transfers")).hasSize(2);
    }

    @Test
    void unknownOutcomeKeepsTheBillLockedUntilTheJobConfirms() throws Exception {
        String seller = activated("Unknown Shop");
        entry(seller, "20.00");
        String billNo = bill(seller);
        channels.sellerTransfer = c -> {
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE);
        };
        assertThat(transfer(billNo).get("status").asString()).isEqualTo("PAYING");
        assertThat(admin.send("POST", OPS + "/bills/" + billNo + "/void", Map.of("reason", "x"))
                        .body())
                .contains("SETTLE_BILL_STATE");

        List<SellerTransferCommand> sent = new ArrayList<>();
        channels.sellerTransfer = c -> {
            sent.add(c);
            return new SellerTransferResult("DONE", "tr_" + c.transferNo(), null);
        };
        runJob();
        awaitPaid(seller, billNo);
        // 结果未知后用同一次数重发，并让渠道先查
        assertThat(sent).singleElement().satisfies(c -> {
            assertThat(c.attempt()).isEqualTo(1);
            assertThat(c.resend()).isTrue();
        });
    }

    @Test
    void newBillsAreTransferredAutomaticallyOnlyWhenSwitchedOn() throws Exception {
        String seller = activated("Auto Shop");
        entry(seller, "15.00");
        String billNo = bill(seller);
        channels.sellerTransfer = c -> new SellerTransferResult("DONE", "tr_" + c.transferNo(), null);
        runJob();
        assertThat(row(seller, billNo).get("status").asString()).isEqualTo("CREATED");
        auto(true);
        try {
            runJob();
            awaitPaid(seller, billNo);
        } finally {
            auto(false);
        }
    }

    @Test
    void reversalWithUnknownOutcomeIsRetried() throws Exception {
        String seller = activated("Reversal Shop");
        entry(seller, "40.00");
        String billNo = bill(seller);
        channels.sellerTransfer = c -> new SellerTransferResult("DONE", "tr_" + c.transferNo(), null);
        transfer(billNo);
        awaitPaid(seller, billNo);
        channels.sellerReversal = c -> {
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE);
        };
        JsonNode pending = ok(admin.send(
                "POST",
                OPS + "/bills/" + billNo + "/recover",
                Map.of("requestNo", "retry-" + seller, "amount", "10.00", "reason", "refund")));
        assertThat(pending.get("status").asString()).isEqualTo("PENDING");

        channels.sellerReversal = c -> new SellerTransferResult(c.resend() ? "DONE" : "REJECTED", "trr_" + seller, "x");
        jdbc.sql("UPDATE pay_seller_transfer SET updated_at = updated_at - INTERVAL 1 HOUR WHERE seller_id = ?")
                .param(seller)
                .update();
        ReflectionTestUtils.invokeMethod(context.getBean("sellerPayoutService"), "retryReversals");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(
                        () -> assertThat(credit("SELLER_PENDING:" + seller)).isEqualByComparingTo("-30.00"));
    }

    void runJob() {
        ReflectionTestUtils.invokeMethod(context.getBean("sellerBillPayoutService"), "run");
    }

    void auto(boolean on) {
        jdbc.sql("UPDATE sys_config SET config_value = ? WHERE config_key = 'settlement.auto-payout'")
                .param(String.valueOf(on))
                .update();
        ReflectionTestUtils.invokeMethod(config, "invalidate");
    }
}
