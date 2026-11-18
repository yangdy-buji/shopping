package com.yuanyuan.supply.api;

/**
 * 收件信息（直发给消费者的地址）。只以密文落采购单（ship_to_enc），不进日志、事件与收件箱明文；{@link #toString()} 只输出州与邮编前 3 位。
 *
 * @param country ISO 3166-1 alpha-2
 */
public record ShipToDto(
        String name,
        String phone,
        String email,
        String line1,
        String line2,
        String city,
        String state,
        String postalCode,
        String country) {

    @Override
    public String toString() {
        String zip = postalCode == null ? "" : postalCode;
        return "ShipToDto[state=" + state + ", zip3=" + (zip.length() >= 3 ? zip.substring(0, 3) : zip) + "]";
    }
}
