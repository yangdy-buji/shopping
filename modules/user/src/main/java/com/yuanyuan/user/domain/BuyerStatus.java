package com.yuanyuan.user.domain;

/**
 * 买家账号状态（user.status，库里存枚举名）。BANNED / CLOSED 不能登录；CLOSED（已注销）不再接收通知。
 * 封禁只能从 NORMAL / FROZEN 进入，解封只能从 BANNED 回到 NORMAL（不记封禁前状态，FROZEN 解封后也是 NORMAL；变更 iteration-5 #703）。
 */
public enum BuyerStatus {
    NORMAL,
    FROZEN,
    BANNED,
    CLOSED;

    public boolean is(String stored) {
        return name().equals(stored);
    }

    /** 未知或为空的库值按不可登录处理。 */
    public static BuyerStatus of(String stored) {
        if (stored == null) {
            return null;
        }
        for (BuyerStatus s : values()) {
            if (s.name().equals(stored)) {
                return s;
            }
        }
        return null;
    }

    /** 登录与会话复核共用的判定（设计 User.ensureCanLogin）。 */
    public static boolean canSignIn(String stored) {
        BuyerStatus s = of(stored);
        return s == NORMAL || s == FROZEN;
    }

    public boolean canBeBanned() {
        return this == NORMAL || this == FROZEN;
    }

    public boolean canBeUnbanned() {
        return this == BANNED;
    }
}
