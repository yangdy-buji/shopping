package com.yuanyuan.aftersale.domain;

/**
 * 回补库存时的货品状况（aftersale_item.restock_condition，库里存枚举名）：可二次销售回补可售，残次回补残次待复核。
 * 未发货仅退款与退回发件人到仓的件按可售回补；自动验收（未人工验收）按残次（变更 iteration-3 #91）。
 */
public enum RestockCondition {
    RESELLABLE,
    DEFECTIVE;

    public static boolean isResellable(String stored) {
        return RESELLABLE.name().equals(stored);
    }
}
