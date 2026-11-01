package com.yuanyuan.promotion.domain;

import com.yuanyuan.promotion.api.PromotionCalcApi.PromoCodeOutcome;

/**
 * 优惠码校验扩展点（模块内部 SPI）：结算页输入优惠码时 quote 只校验、不兑换、不占用（营销“防薅羊毛·不可转让”）。
 * 设计没有给出独立的优惠码 SPI 接口，这里在模块内部定义，不放 api（迭代 2 设计变更 #57）；迭代 3 由 promo_code 表实现
 * （通用码 / 一次性码、有效期与兑换上限、输错限流与人机验证）。迭代 2 的桩实现一律返回无效。
 */
public interface PromoCodeValidator {

    /**
     * @param code 买家输入（已去首尾空白）
     * @param buyerId 游客为空
     */
    PromoCodeOutcome validate(String code, Long buyerId);
}
