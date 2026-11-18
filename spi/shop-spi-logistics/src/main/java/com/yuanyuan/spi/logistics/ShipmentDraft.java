package com.yuanyuan.spi.logistics;

import java.util.List;

/** @param candidateServices 标准服务码（如 USPS_GROUND_ADVANTAGE、UPS_GROUND）；为空表示不限 */
public record ShipmentDraft(
        ShippingParty from,
        ShippingParty to,
        Parcel parcel,
        ShipmentDirection direction,
        List<String> candidateServices,
        ShipmentOptions options) {

    public ShipmentDraft {
        candidateServices = candidateServices == null ? List.of() : List.copyOf(candidateServices);
    }
}
