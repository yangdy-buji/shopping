package com.yuanyuan.inventory.domain;

/**
 * 仓库类型（warehouse.type 存字符串，同 {@link WarehouseStatus} 的做法；取值与 platform-config 的 ShipNodeType 同名，交易落单按名解析业务身份）。
 * {@link #SUPPLIER} 是供应商虚拟仓（供应链 S1，评审页 B5、B6）：可售数只经 StockManageApi.syncSupplierAvailable 写入，
 * 不能人工调整、不能作退货入仓目标、不能设为默认仓，不记库存价值（不参与移动加权成本、出库不记成本、不发 StockValueChanged）。
 */
public enum WarehouseType {
    SELF_OPERATED,
    THIRD_PARTY,
    SELLER_SITE,
    SUPPLIER;

    public static boolean isSupplier(String type) {
        return SUPPLIER.name().equals(type);
    }

    /** 按名解析；未知或为空返回 null。 */
    public static WarehouseType parse(String type) {
        if (type == null) {
            return null;
        }
        for (WarehouseType t : values()) {
            if (t.name().equals(type)) {
                return t;
            }
        }
        return null;
    }
}
