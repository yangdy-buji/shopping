package com.yuanyuan.merchant.api;

import java.util.Set;

/** 商家员工的预置角色（变更 iteration-5 #1065）；权限只在代码里定义，改了对所有商家立即生效。 */
public enum SellerRole {
    OWNER(Set.of(
            SellerPermissions.PROFILE,
            SellerPermissions.STAFF,
            SellerPermissions.PRODUCT,
            SellerPermissions.ORDER_READ,
            SellerPermissions.ORDER_SHIP,
            SellerPermissions.AFTERSALE,
            SellerPermissions.SETTLEMENT)),
    PRODUCT(Set.of(SellerPermissions.PRODUCT)),
    SERVICE(Set.of(SellerPermissions.ORDER_READ, SellerPermissions.AFTERSALE)),
    WAREHOUSE(Set.of(SellerPermissions.ORDER_READ, SellerPermissions.ORDER_SHIP));

    private final Set<String> permissions;

    SellerRole(Set<String> permissions) {
        this.permissions = permissions;
    }

    public Set<String> permissions() {
        return permissions;
    }
}
