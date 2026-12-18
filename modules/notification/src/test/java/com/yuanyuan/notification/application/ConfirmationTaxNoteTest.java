package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.notification.application.TradeMailListener.Line;
import com.yuanyuan.notification.application.TradeMailListener.OrderDigest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 订单确认邮件的税额说明：零元单不写 “(estimated)”，与页面一致（变更 iteration-5 #783；staging 走查 B8-1）。 */
class ConfirmationTaxNoteTest {

    static OrderDigest digest(String orderNo, String tax, String pay, boolean estimated) {
        return new OrderDigest(
                orderNo,
                List.of(new Line("Mug", "1", pay, Map.of(), "100.00")),
                "100.00",
                "110.00",
                "10.00",
                tax,
                "0.00",
                pay,
                estimated,
                Instant.parse("2026-11-27T18:00:00Z"),
                null);
    }

    static String taxNote(List<OrderDigest> subs) {
        return TradeMailListener.confirmationVariables("P1", subs, "No payment needed", "https://www.a.test")
                .get("taxNote");
    }

    @Test
    void zeroPayOrderHasNoEstimatedNote() {
        assertThat(taxNote(List.of(digest("S1", "0.00", "0.00", true)))).isEmpty();
        assertThat(TradeMailListener.confirmationVariables(
                                "P1", List.of(digest("S1", "0.00", "0.00", true)), null, "https://www.a.test")
                        .get("payAmount"))
                .isEqualTo("$0.00");
    }

    @Test
    void paidOrderKeepsEstimatedNoteEvenWhenTaxIsZero() {
        assertThat(taxNote(List.of(digest("S1", "6.90", "60.00", true)))).isEqualTo(" (estimated)");
        assertThat(taxNote(List.of(digest("S1", "0.00", "60.00", true)))).isEqualTo(" (estimated)");
        assertThat(taxNote(List.of(digest("S1", "6.90", "60.00", false)))).isEmpty();
    }

    @Test
    void zeroPayIsJudgedOnTheWholeParentOrder() {
        assertThat(taxNote(List.of(digest("S1", "0.00", "0.00", true), digest("S2", "1.20", "20.00", true))))
                .isEqualTo(" (estimated)");
        assertThat(taxNote(List.of(digest("S1", "0.00", "0.00", true), digest("S2", "0.00", "0.00", true))))
                .isEmpty();
    }

    @Test
    void placedOnCarriesTimeAndZoneSoTheDayIsUnambiguous() {
        // 2026-11-27T18:00Z = 洛杉矶 10:00 AM PST
        assertThat(TradeMailListener.confirmationVariables(
                                "P1", List.of(digest("S1", "6.90", "60.00", false)), null, "https://www.a.test")
                        .get("paidAt"))
                .isEqualTo("Nov 27, 2026, 10:00 AM PST");
    }
}
