package com.yuanyuan.web.buyer.trade;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.trade.api.CheckoutApi;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 提交结果的下一步动作（cn-#31）：3DS 仍放在 nextActionClientSecret（旧前端照用）；微信的参数包 / 扫码链接只放 nextAction。 */
class SubmitResponseTest {

    static CheckoutApi.SubmitOrderView view(String status, String value, String type) {
        return new CheckoutApi.SubmitOrderView(
                "P1", List.of("O1"), null, null, null, "PAY1", status, value, null, type);
    }

    @Test
    void legacyThreeDsKeepsClientSecretAndTypedAction() {
        OrderResponses.SubmitResponse r = OrderResponses.SubmitResponse.of(new CheckoutApi.SubmitOrderView(
                "P1", List.of("O1"), null, null, null, "PAY1", "REQUIRES_ACTION", "pi_3ds_secret", null));

        assertThat(r.nextActionClientSecret()).isEqualTo("pi_3ds_secret");
        assertThat(r.nextAction()).isEqualTo(new OrderResponses.NextAction("CLIENT_SECRET", "pi_3ds_secret"));
    }

    @Test
    void wechatQrCodeOnlyInNextAction() {
        OrderResponses.SubmitResponse r =
                OrderResponses.SubmitResponse.of(view("REQUIRES_ACTION", "weixin://wxpay/bizpayurl?pr=a", "QR_CODE"));

        assertThat(r.nextActionClientSecret()).isNull();
        assertThat(r.nextAction().type()).isEqualTo("QR_CODE");
        assertThat(r.nextAction().value()).isEqualTo("weixin://wxpay/bizpayurl?pr=a");
    }

    @Test
    void noActionWhenNothingToDo() {
        OrderResponses.SubmitResponse r = OrderResponses.SubmitResponse.of(view("SUCCEEDED", null, null));

        assertThat(r.nextAction()).isNull();
        assertThat(r.nextActionClientSecret()).isNull();
    }
}
