package com.yuanyuan.channel.logistics.api;

/** 面单方向：OUTBOUND 正向、RETURN 退货（EasyPost is_return = true，收发件人由渠道对调）。 */
public enum ShipmentDirection {
    OUTBOUND,
    RETURN
}
