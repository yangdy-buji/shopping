package com.yuanyuan.b2b.api;

/** 商机状态（设计 22-B2B 贸易站 §5.3）。声明顺序即漏斗顺序；迁移规则只在 domain 的 OpportunityActionPolicy。 */
public enum OpportunityStatus {
    NEW,
    FOLLOWING,
    QUOTED,
    SAMPLING,
    NEGOTIATING,
    WON,
    LOST,
    /** 垃圾或重复。 */
    INVALID;

    public boolean closed() {
        return this == WON || this == LOST || this == INVALID;
    }

    /**
     * 买家看到的状态。“已报价”只在确有发给本人的报价时出现（商机可以不经发送报价而推进），样品与谈判阶段不另设状态。
     *
     * @param hasQuote 有已发送给本人的报价
     */
    public BuyerStatus buyerStatus(boolean hasQuote) {
        if (closed()) {
            return BuyerStatus.CLOSED;
        }
        if (hasQuote) {
            return BuyerStatus.QUOTED;
        }
        return this == NEW ? BuyerStatus.RECEIVED : BuyerStatus.IN_PROGRESS;
    }

    /** 买家可见的询盘状态，只有这四个。 */
    public enum BuyerStatus {
        RECEIVED,
        IN_PROGRESS,
        QUOTED,
        CLOSED
    }
}
