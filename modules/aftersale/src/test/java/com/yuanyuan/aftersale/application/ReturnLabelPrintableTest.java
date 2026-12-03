package com.yuanyuan.aftersale.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReturnShipmentRow;
import org.junit.jupiter.api.Test;

/** 面单下载地址只给 http(s) 链接（cn-#34）：中国站快递鸟退货件上门取件，面单引用不给买家；内部仍以 label_url 非空表示已有面单。 */
class ReturnLabelPrintableTest {

    @Test
    void onlyHttpLabelUrlsAreShown() {
        assertThat(AftersaleViews.printable("https://labels.example/AS1.pdf"))
                .isEqualTo("https://labels.example/AS1.pdf");
        assertThat(AftersaleViews.printable("http://localhost:12112/labels/AS1.pdf"))
                .isEqualTo("http://localhost:12112/labels/AS1.pdf");
        assertThat(AftersaleViews.printable("kdniao:SF:ASCN1-1:SF7100000000002"))
                .isNull();
        assertThat(AftersaleViews.printable(null)).isNull();
    }

    @Test
    void pickupReturnStillCountsAsLabeledButHidesTheLink() {
        ReturnShipmentRow r = new ReturnShipmentRow();
        r.method = "PREPAID_LABEL";
        r.carrierCode = "SF";
        r.trackingNo = "SF7100000000002";
        r.labelUrl = "kdniao:SF:ASCN1-1:SF7100000000002";
        assertThat(AftersaleViews.labelIssue(r)).isNull();
        var label = AftersaleViews.label(r);
        assertThat(label).isNotNull();
        assertThat(label.labelUrl()).isNull();
        assertThat(label.trackingNo()).isEqualTo("SF7100000000002");
    }
}
