package com.yuanyuan.promotion.application;

import com.yuanyuan.promotion.api.PromotionCalcApi.PromoCodeOutcome;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.domain.PromoCodeValidator;
import org.springframework.stereotype.Component;

/** 迭代 2 优惠码桩：任何码都返回无效（PROMO_CODE_INVALID 的文案）。迭代 3 用真实实现替换本类。 */
@Component
class UnsupportedPromoCodeValidator implements PromoCodeValidator {

    @Override
    public PromoCodeOutcome validate(String code, Long buyerId) {
        return new PromoCodeOutcome(code, false, PromotionError.PROMO_CODE_INVALID.defaultMessage());
    }
}
