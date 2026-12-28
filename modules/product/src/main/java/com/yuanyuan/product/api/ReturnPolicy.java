package com.yuanyuan.product.api;

/**
 * 退货政策：是否可退、天数、退货运费是否由买家承担、政策版本。
 *
 * @param qualityHours 生鲜口径（cn-#145）：非空时签收或自提后这么多小时内有质量问题可凭照片申请，仅退款、不寄回、不补发，且不支持无理由退货
 *     （returnable 必须为 false）；为空按站点的质量问题天数。存量 JSON 没有这个字段，读出来为空
 */
public record ReturnPolicy(
        boolean returnable,
        int returnDays,
        boolean buyerPaysReturnShipping,
        String policyVersion,
        Integer qualityHours) {

    public static final int MAX_QUALITY_HOURS = 720;

    public ReturnPolicy(boolean returnable, int returnDays, boolean buyerPaysReturnShipping, String policyVersion) {
        this(returnable, returnDays, buyerPaysReturnShipping, policyVersion, null);
    }

    /** 生鲜商品可用的政策：有时限、时限有效，且有政策版本（没有版本时售后会按平台默认的退货天数算）。 */
    public boolean usableForPerishable() {
        return qualityHours != null && qualityHoursValid() && policyVersion != null;
    }

    /** 时限在 1–720 小时，且只用于不可无理由退货的商品；没填时限总是有效。 */
    public boolean qualityHoursValid() {
        return qualityHours == null
                || (!returnable && returnDays == 0 && qualityHours >= 1 && qualityHours <= MAX_QUALITY_HOURS);
    }
}
