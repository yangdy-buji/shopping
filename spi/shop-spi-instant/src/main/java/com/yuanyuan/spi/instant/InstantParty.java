package com.yuanyuan.spi.instant;

import com.yuanyuan.spi.Address;
import java.util.Objects;

/** 取货点（门店）或收货人：联系人、中国地址（省市区）与坐标。{@link #toString()} 不输出姓名、电话、街道与坐标。 */
public record InstantParty(String name, String phone, Address address, GeoPoint point) {

    public InstantParty {
        if (name == null || name.isBlank() || phone == null || phone.isBlank()) {
            throw new IllegalArgumentException("contact name and phone are required");
        }
        Objects.requireNonNull(address, "address");
        Objects.requireNonNull(point, "point");
    }

    @Override
    public String toString() {
        return "InstantParty[contact=***, address=" + address + "]";
    }
}
