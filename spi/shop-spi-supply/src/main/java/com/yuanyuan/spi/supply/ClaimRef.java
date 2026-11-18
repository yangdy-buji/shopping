package com.yuanyuan.spi.supply;

/**
 * 供应商索赔单的引用。
 *
 * @param claimId 供应商索赔单 id
 * @param claimNo 平台索赔单号
 */
public record ClaimRef(String claimId, String claimNo) {

    public ClaimRef {
        Models.text(claimId, "claim.claimId");
        Models.text(claimNo, "claim.claimNo");
    }
}
