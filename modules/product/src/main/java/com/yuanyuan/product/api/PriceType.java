package com.yuanyuan.product.api;

/** 价格类型（价格模型 PriceType）。改价单与 offer_price.price_type 用这些值。 */
public enum PriceType {
    /** 标准售价（日常售价）；对外取价结果与 PriceChanged 中记作 LIST（见 PriceQueryApi）。 */
    REGULAR,
    /** 限时价：带开始、结束时间，窗口内替代标准售价。 */
    SALE,
    /** 厂商建议零售价：商家提交、运营核验，核验有效期 90 天。 */
    MSRP,
    /** 单位成本：库存模块入库成本就绪前由运营临时录入，不展示。 */
    COST
}
