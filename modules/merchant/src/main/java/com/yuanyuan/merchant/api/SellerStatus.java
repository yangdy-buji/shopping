package com.yuanyuan.merchant.api;

/** seller.status 的取值。 */
public final class SellerStatus {

    /** 已邀请，资料未通过审核：只能填资料。 */
    public static final String ONBOARDING = "ONBOARDING";

    public static final String ACTIVE = "ACTIVE";
    /** 暂停：不能新增或修改商品，仍要处理已有订单、售后与结算。 */
    public static final String SUSPENDED = "SUSPENDED";

    /** 已关闭：不能登录。 */
    public static final String CLOSED = "CLOSED";

    private SellerStatus() {}
}
