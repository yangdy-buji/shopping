package com.yuanyuan.channel.logistics.infrastructure;

/** 出站调用行（create_shipment 防重复购买）。 */
public class OutboundCallRow {
    public Long id;
    public String provider;
    public String operation;
    public String idempotencyKey;
    public String reference;
    public String providerShipmentId;
    public String status;
    public String result;
    public String errorCode;
}
