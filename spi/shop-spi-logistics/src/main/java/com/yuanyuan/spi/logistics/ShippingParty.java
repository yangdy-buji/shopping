package com.yuanyuan.spi.logistics;

import com.yuanyuan.spi.Address;

/**
 * 寄件人或收件人：联系人加 shop-spi-base 的 {@link Address}。含明文个人信息，只用于发给供应商；{@link #toString()} 不输出姓名、电话、邮箱与街道。
 *
 * @param residential 住宅地址（影响附加费与服务选择），未知为空
 */
public record ShippingParty(
        String name, String company, Address address, String phone, String email, Boolean residential) {

    @Override
    public String toString() {
        return "ShippingParty[name=***, address=" + address + ", residential=" + residential + "]";
    }
}
