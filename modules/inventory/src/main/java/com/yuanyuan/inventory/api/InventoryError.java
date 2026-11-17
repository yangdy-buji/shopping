package com.yuanyuan.inventory.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 库存模块错误码（前缀 INV_）。message 是面向用户的英文文案。 */
public enum InventoryError implements ErrorCode {
    /** 主商品行库存不足（{@link StockShortageException}，details.lines 为缺货行）。 */
    INV_STOCK_NOT_ENOUGH(ErrorCategory.BUSINESS_RULE, "Some items are out of stock."),
    /** 服务类行（安装、送装一体）不占库存，由交易过滤；误传时拒绝。 */
    INV_SERVICE_NOT_STOCKED(ErrorCategory.INVALID_ARGUMENT, "Service items are not stocked."),
    /** 父单已释放（tombstone 未过期），迟到的预占请求拒绝（防悬挂）。 */
    INV_ORDER_ABORTED(ErrorCategory.CONFLICT, "This order has already been cancelled."),
    INV_ALLOCATION_STATE(ErrorCategory.CONFLICT, "The stock allocation is not in a valid state for this operation."),
    INV_ALLOCATION_NOT_FOUND(ErrorCategory.NOT_FOUND, "Stock allocation not found."),
    /** offer 在该仓没有库存行：服务类 offer、待审核未绑定产品的 offer，或不属于本商家。 */
    INV_STOCK_NOT_FOUND(ErrorCategory.NOT_FOUND, "This item has no stock record in the warehouse."),
    INV_WAREHOUSE_NOT_FOUND(ErrorCategory.NOT_FOUND, "Warehouse not found."),
    INV_QUANTITY_INVALID(ErrorCategory.INVALID_ARGUMENT, "Quantity is invalid."),
    /** 调整后可售、残次等数量会变为负数。 */
    INV_ADJUST_INSUFFICIENT(ErrorCategory.BUSINESS_RULE, "Not enough stock for this adjustment."),
    INV_ADJUSTMENT_NOT_FOUND(ErrorCategory.NOT_FOUND, "Adjustment not found."),
    INV_ADJUSTMENT_STATE(ErrorCategory.CONFLICT, "This adjustment can no longer be changed."),
    /** 出库数量超过分配中尚未出库的数量。 */
    INV_SHIP_EXCEEDS(ErrorCategory.BUSINESS_RULE, "Shipped quantity exceeds the allocated quantity."),
    INV_CONCURRENT_UPDATE(ErrorCategory.CONFLICT, "Stock was modified. Please refresh and try again."),
    /** 迭代 2：默认仓不可停用或取消默认（每个卖家、每种 operatorType 须有一个默认仓）。 */
    INV_WAREHOUSE_DEFAULT_REQUIRED(ErrorCategory.BUSINESS_RULE, "A default warehouse is required."),
    /** 迭代 2：同一卖家仓库编码重复（不同内容的重复创建）。 */
    INV_WAREHOUSE_CODE_DUPLICATE(ErrorCategory.CONFLICT, "A warehouse with this code already exists."),
    /** 迭代 2：选仓规则链非法（未知规则、重复、maxPackages 超出 1–3）。 */
    INV_RULE_CHAIN_INVALID(ErrorCategory.INVALID_ARGUMENT, "The sourcing rule chain is invalid."),
    /** 供应链 S1：开关 inventory.supplier-warehouse 关闭时建供应商虚拟仓或同步可售数。 */
    INV_SUPPLIER_WAREHOUSE_DISABLED(ErrorCategory.BUSINESS_RULE, "Supplier warehouses are not enabled."),
    /** 供应链 S1：同步可售数的目标仓不是供应商虚拟仓（SUPPLIER）。 */
    INV_NOT_SUPPLIER_WAREHOUSE(ErrorCategory.BUSINESS_RULE, "This warehouse is not a supplier warehouse."),
    /** 供应链 S1：供应商虚拟仓的数量只能由供应商同步写入，不能人工入库、调整、盘点或报损。 */
    INV_SUPPLIER_WAREHOUSE_MANUAL(
            ErrorCategory.BUSINESS_RULE,
            "Stock in a supplier warehouse is synced from the supplier and cannot be adjusted manually."),
    /** 供应链 S1：退货不能入供应商虚拟仓（直发退货回平台自己的退货地址）。 */
    INV_SUPPLIER_WAREHOUSE_RESTORE(
            ErrorCategory.BUSINESS_RULE, "Returns cannot be received into a supplier warehouse.");

    private final ErrorCategory category;
    private final String message;

    InventoryError(ErrorCategory category, String message) {
        this.category = category;
        this.message = message;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public ErrorCategory category() {
        return category;
    }

    @Override
    public String defaultMessage() {
        return message;
    }
}
