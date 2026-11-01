package com.yuanyuan.product.domain.price;

/** offer_price.status：由写入与定时任务维护，只用于后台展示与发事件；取价按窗口判断。 */
public enum PriceStatus {
    SCHEDULED,
    ACTIVE,
    EXPIRED,
    CANCELED
}
