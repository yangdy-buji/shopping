package com.yuanyuan.merchant.api;

/** 商家后台的权限点；与平台员工的 {@code Permissions} 分开，前缀不同，互不相通。 */
public final class SellerPermissions {

    /** 商家资料、资质与收款账户。 */
    public static final String PROFILE = "seller:profile";

    public static final String STAFF = "seller:staff";
    public static final String PRODUCT = "seller:product";
    public static final String ORDER_READ = "seller:order:read";
    public static final String ORDER_SHIP = "seller:order:ship";
    public static final String AFTERSALE = "seller:aftersale";
    public static final String SETTLEMENT = "seller:settlement";

    private SellerPermissions() {}
}
