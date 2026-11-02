package com.yuanyuan.fulfillment.domain;

import com.yuanyuan.fulfillment.api.TrackStatus;

/**
 * 包裹轨迹状态机（履约“轨迹状态映射”）：只向前推进；EXCEPTION 可从任一未终结状态进入，之后出现正常轨迹即恢复；
 * DELIVERED、RETURN_TO_SENDER 为终态，之后的轨迹只记录不改状态。“首次 in_transit = 已揽收”：包裹还没有揽收时间时把 IN_TRANSIT 视为 PICKED_UP。
 */
public final class TrackProgress {

    private TrackProgress() {}

    public static int rank(TrackStatus s) {
        return switch (s) {
            case PRE_TRANSIT -> 0;
            case PICKED_UP -> 1;
            case IN_TRANSIT -> 2;
            case OUT_FOR_DELIVERY -> 3;
            case EXCEPTION -> 4;
            case DELIVERED, RETURN_TO_SENDER -> 9;
        };
    }

    public static boolean terminal(TrackStatus s) {
        return s == TrackStatus.DELIVERED || s == TrackStatus.RETURN_TO_SENDER;
    }

    /** 渠道 IN_TRANSIT 在包裹尚未揽收时视为 PICKED_UP。 */
    public static TrackStatus normalize(TrackStatus incoming, boolean pickedUp) {
        return incoming == TrackStatus.IN_TRANSIT && !pickedUp ? TrackStatus.PICKED_UP : incoming;
    }

    /** 是否把包裹状态从 current 推进到 next。 */
    public static boolean advances(TrackStatus current, TrackStatus next) {
        if (current == next || terminal(current)) {
            return false;
        }
        if (next == TrackStatus.EXCEPTION) {
            return true;
        }
        if (current == TrackStatus.EXCEPTION) {
            return next != TrackStatus.PRE_TRANSIT;
        }
        return rank(next) > rank(current);
    }

    /** 承运商已实际接收（揽收及以后）。 */
    public static boolean scanned(TrackStatus s) {
        return s != TrackStatus.PRE_TRANSIT && s != TrackStatus.EXCEPTION;
    }
}
