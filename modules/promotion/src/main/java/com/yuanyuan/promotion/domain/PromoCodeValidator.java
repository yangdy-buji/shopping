package com.yuanyuan.promotion.domain;

import com.yuanyuan.promotion.api.PromotionCalcApi.PromoCodeOutcome;
import java.time.Instant;

/**
 * 优惠码校验（模块内部，迭代 2 #57 的扩展点）：结算页输入优惠码时 quote 只校验、不兑换、不占用（营销“防薅羊毛·不可转让”）。
 * 迭代 3 由 promo_code 表实现（通用码 / 一次性码、兑换上限与预算、每人限用、输错限流）。
 */
public interface PromoCodeValidator {

    /**
     * @param code 买家输入（已去首尾空白）
     * @param buyerId 游客为空
     * @param clientKey 输错限流的会话 / IP 维度，可空
     */
    CodeCheck validate(String code, Long buyerId, String clientKey, Instant now);

    /** @param candidate 有效时为可参与计算的券候选（codeId 非空），无效为空 */
    record CodeCheck(PromoCodeOutcome outcome, CouponCandidate candidate) {}
}
