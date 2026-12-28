package com.yuanyuan.aftersale.application;

/** 商品行不可申请售后的原因，直接显示在买家申请页；按站点语言（中国站中文，cn-#76）。 */
enum NotAllowed {
    WITH_MAIN_ITEM("This item is returned together with the item it came with.", "该商品随主商品一起退货。"),
    ALREADY_REFUNDED("This item has already been refunded.", "该商品已退款。"),
    OPEN_REQUEST("There is already an open request for this item.", "该商品已有进行中的售后申请。"),
    WINDOW_CLOSED("The return window for this item has closed.", "该商品已超过可申请售后的时间。"),
    SERVICE_LOCKED("This service can't be changed right now.", "该服务当前不能申请售后。"),
    REFUND_WITH_MAIN_ITEM("This item is refunded together with the item it came with.", "该商品随主商品一起退款。"),
    NOT_ISSUED("This item hasn't been delivered yet. Cancel the order instead.", "该商品尚未发放，请直接取消订单。"),
    NOTHING_LEFT("There is nothing left to refund on this item.", "该商品没有可退金额。"),
    PICKUP_CUTOFF(
            "The store has already ordered your items, so you can't cancel this order yourself. Contact the store if there is a problem.",
            "已过截单时间，门店已为你备货，不能自己取消，有问题请联系门店。"),
    PICKUP_OVERDUE(
            "The pickup deadline has passed. Orders not picked up in time aren't refunded. Contact the store.",
            "已过最晚取货时间，逾期未取不退款，请尽快联系门店取货。"),
    PICKUP_UNCOLLECTED(
            "This order wasn't picked up in time and has been closed. It can't be refunded.", "该订单逾期未取，已结案，不能退款。");

    private final String en;
    private final String zh;

    NotAllowed(String en, String zh) {
        this.en = en;
        this.zh = zh;
    }

    String text(boolean cn) {
        return cn ? zh : en;
    }
}
