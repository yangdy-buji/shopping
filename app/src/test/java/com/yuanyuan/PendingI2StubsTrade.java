package com.yuanyuan;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 迭代 2 切片 4（购物车、结算与下单）依赖但由并行切片实现的 api 的测试替身（通用约定：合并时由协调人删除）：履约运费与预计送达（切片 1）、
 * 营销空实现与优惠码桩、税（切片 2）、支付（切片 3）。按接口类型判断缺席（真实实现合并后自动让位）；替身实现在 {@link TradeTestDoubles}。
 * 计价引擎已用 shop-pricing-core 的真实实现、风控用 main 上的用户模块实现。
 */
@Configuration(proxyBeanMethods = false)
public class PendingI2StubsTrade {

    @Bean
    @ConditionalOnMissingBean(FulfillmentApi.class)
    FulfillmentApi pendingI2Fulfillment() {
        return new TradeTestDoubles.StubFulfillment();
    }

    @Bean
    @ConditionalOnMissingBean(PromotionCalcApi.class)
    PromotionCalcApi pendingI2Promotion() {
        return new TradeTestDoubles.StubPromotion();
    }

    @Bean
    @ConditionalOnMissingBean(TaxProvider.class)
    TaxProvider pendingI2Tax() {
        return new TradeTestDoubles.StubTax();
    }

    @Bean
    @ConditionalOnMissingBean(PaymentApi.class)
    PaymentApi pendingI2Payment(PayTokenSigner signer) {
        return new TradeTestDoubles.StubPayment(signer);
    }
}
