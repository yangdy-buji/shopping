package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 打单失败说明的来源（cn-#93）：被拒的取 details.providerCode，其余渠道错误取原因异常的说明，截到列宽。 */
class LabelPurchaserDetailTest {

    @Test
    void rejectedDetailComesFromTheProviderCode() {
        assertThat(LabelPurchaser.detail(new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT, "rejected", Map.of("providerCode", "105 没有可用套餐"))))
                .isEqualTo("105 没有可用套餐");
    }

    @Test
    void otherErrorsUseTheCauseAndAreCutToTheColumn() {
        BizException e = new BizException(
                CommonError.COMMON_INVALID_ARGUMENT, "unavailable", new IllegalStateException("x".repeat(300)));
        assertThat(LabelPurchaser.detail(e)).hasSize(LabelPurchaser.DETAIL_MAX);
        assertThat(LabelPurchaser.detail(new BizException(CommonError.COMMON_INVALID_ARGUMENT)))
                .isNull();
    }
}
