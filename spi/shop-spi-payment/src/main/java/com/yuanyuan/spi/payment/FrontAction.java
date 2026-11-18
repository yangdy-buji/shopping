package com.yuanyuan.spi.payment;

/** 前端动作：Stripe 为 CLIENT_SECRET（3DS 时前端 handleNextAction），跳转类渠道为 REDIRECT_URL。 */
public record FrontAction(Type type, String value) {

    public enum Type {
        CLIENT_SECRET,
        REDIRECT_URL,
        NONE
    }

    public static FrontAction none() {
        return new FrontAction(Type.NONE, null);
    }

    /** client secret 是前端凭据，不进日志。 */
    @Override
    public String toString() {
        return "FrontAction[type=" + type + ", value=" + (value == null ? null : "***") + "]";
    }
}
