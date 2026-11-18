package com.yuanyuan.spi.logistics;

/** 面单方向：OUTBOUND 正向、RETURN 退货（收发件人按原发货单传入，由供应商对调）。 */
public enum ShipmentDirection {
    OUTBOUND,
    RETURN
}
