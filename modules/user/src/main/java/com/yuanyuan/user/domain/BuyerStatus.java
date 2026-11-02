package com.yuanyuan.user.domain;

/** 买家账号状态（user.status，库里存枚举名）。BANNED / CLOSED 不能登录；CLOSED（已注销）不再接收通知。 */
public enum BuyerStatus {
    NORMAL,
    FROZEN,
    BANNED,
    CLOSED;

    public boolean is(String stored) {
        return name().equals(stored);
    }
}
