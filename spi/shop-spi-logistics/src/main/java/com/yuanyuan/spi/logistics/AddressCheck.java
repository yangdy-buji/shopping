package com.yuanyuan.spi.logistics;

import com.yuanyuan.spi.Address;

/** 待校验的地址（含明文个人信息，只用于发给供应商）；{@link #toString()} 不输出姓名、电话与街道。 */
public record AddressCheck(String name, String phone, Address address) {

    @Override
    public String toString() {
        return "AddressCheck[name=***, address=" + address + "]";
    }
}
