package com.yuanyuan.fulfillment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.fulfillment.domain.ReturnToSenderReasons.Point;
import com.yuanyuan.fulfillment.domain.ReturnToSenderReasons.Reason;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 退回发件人原因映射（一期收尾切片 F，变更 iteration-4 #394）：先看 status_detail，再看承运商轨迹文字，最后回看更早的轨迹。 */
class ReturnToSenderReasonsTest {

    @ParameterizedTest(name = "{0} / {1} → {2}")
    @CsvSource(
            delimiter = '|',
            value = {
                // EasyPost 文档列出的 status_detail
                "return_to_sender/address_correction | Return to Sender                                   | ADDRESS",
                "return_to_sender/refused            | Return to Sender                                   | REFUSED",
                "return_to_sender/expired            | Return to Sender                                   | UNCLAIMED",
                // 承运商侧常见的地址类明细（防御：文档未列出，但出现时按地址处理）
                "return_to_sender/address_not_found  | Return to Sender                                   | ADDRESS",
                "return_to_sender/incorrect_address  | Return to Sender                                   | ADDRESS",
                "return_to_sender/insufficient_address | Return to Sender                                 | ADDRESS",
                // status_detail 只是通用的 return：看 USPS 等承运商的退回原因文字
                // EasyPost 测试模式 EZ5000000005 的真实退回轨迹（2026-12-03 用测试 key 核实，checklist F1）
                "return_to_sender/return | Address Does Not Exist - Returning to Sender                   | ADDRESS",
                "return_to_sender/return | Return to Sender - Insufficient Address                        | ADDRESS",
                "return_to_sender/return | Return to Sender: No Such Number                               | ADDRESS",
                "return_to_sender/return | Return to Sender - Not Deliverable as Addressed - Unable to Forward | ADDRESS",
                "return_to_sender/return | Return to Sender - Attempted Not Known                         | ADDRESS",
                "return_to_sender/return | Return to Sender - Vacant                                      | ADDRESS",
                "return_to_sender/return | Return to Sender - Moved, Left No Address                       | ADDRESS",
                "return_to_sender/return | Return to Sender - Refused                                     | REFUSED",
                "return_to_sender/return | Refused by addressee                                           | REFUSED",
                "return_to_sender/return | Return to Sender - Unclaimed                                   | UNCLAIMED",
                "return_to_sender/return | Not picked up - returning to sender                            | UNCLAIMED",
                "return_to_sender/return | Delivery Attempted - Returning to Sender                       | OTHER",
                "return_to_sender        |                                                                | OTHER",
            })
    void classifiesOnePoint(String raw, String message, Reason expected) {
        assertThat(ReturnToSenderReasons.classify(List.of(new Point(raw, message))))
                .isEqualTo(expected);
    }

    @Test
    void refusedWinsOverTheWordAddresseeAndUnclaimedOverAddress() {
        assertThat(ReturnToSenderReasons.of(null, "Refused by addressee")).isEqualTo(Reason.REFUSED);
        assertThat(ReturnToSenderReasons.of("return", "Unclaimed - address on file"))
                .isEqualTo(Reason.UNCLAIMED);
    }

    @Test
    void looksBackAtEarlierExceptionScansWhenTheReturnScanIsGeneric() {
        // 承运商常把原因写在退回之前的异常扫描上，退回那一条只有通用的 return
        List<Point> newestFirst = List.of(
                new Point("return_to_sender/return", "Delivery Attempted - Returning to Sender"),
                new Point("failure/delivery_exception", "Delivery Exception - Insufficient Address"),
                new Point("in_transit/arrived_at_facility", "Arrived at USPS Regional Facility"));
        assertThat(ReturnToSenderReasons.classify(newestFirst)).isEqualTo(Reason.ADDRESS);
    }

    @Test
    void theNewestSpecificReasonWins() {
        List<Point> newestFirst = List.of(
                new Point("return_to_sender/refused", "Refused"),
                new Point("failure/address_correction", "Address corrected"));
        assertThat(ReturnToSenderReasons.classify(newestFirst)).isEqualTo(Reason.REFUSED);
    }

    @Test
    void emptyOrUnknownHistoryIsOther() {
        assertThat(ReturnToSenderReasons.classify(List.of())).isEqualTo(Reason.OTHER);
        assertThat(ReturnToSenderReasons.classify(null)).isEqualTo(Reason.OTHER);
        assertThat(ReturnToSenderReasons.of("return", "Business closed")).isEqualTo(Reason.OTHER);
    }
}
