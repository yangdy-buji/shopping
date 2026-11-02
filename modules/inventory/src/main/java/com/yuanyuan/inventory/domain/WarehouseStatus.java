package com.yuanyuan.inventory.domain;

/** 仓库状态（warehouse.status 存字符串）：只有 ACTIVE 参与选仓、计入有货、可作改派目标；默认仓不可停用。 */
public enum WarehouseStatus {
    ACTIVE,
    SUSPENDED,
    CLOSED;

    public static boolean isActive(String status) {
        return ACTIVE.name().equals(status);
    }
}
