package com.yuanyuan.common.model;

/**
 * 商家与平台的合作模式（多商家，变更 iteration-5 #1063）。挂在卖家上，下单时快照到子单，之后调整不影响旧订单。库与事件 JSON 按 name 存取。
 */
public enum CooperationMode {
    /** 自营：平台自己的货，平台是卖家。 */
    SELF,
    /** 联营：商家供货，平台以自己的名义卖；货款是平台收入，卖出后按扣点与商家结算。 */
    CONSIGNMENT,
    /** 平台入驻：商家是卖家，平台只收佣金；货款是代收，不计平台收入。 */
    MARKETPLACE;

    /** 历史数据与旧事件没有该字段，都是自营订单。 */
    public static CooperationMode orSelf(CooperationMode value) {
        return value == null ? SELF : value;
    }

    /** 平台是否为买家合同里的卖家（收入按全额确认、平台开票）。 */
    public boolean platformIsSeller() {
        return this != MARKETPLACE;
    }
}
