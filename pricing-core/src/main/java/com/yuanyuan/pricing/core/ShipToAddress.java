package com.yuanyuan.pricing.core;

/**
 * 计价用收货地址（运费按州 / 邮编、税按完整地址）。含个人信息，只在计价内存中使用，不得写日志或事件。
 * 交易从用户模块 AddressSnapshot 映射；DISPLAY / CART 可只有 zip 或为空。
 *
 * @param regionCode 中国站 6 位行政区划代码（运费模板按省份匹配，取前两位；中国站 C3-3c，cn-#35），美国站为空
 */
public record ShipToAddress(
        String line1, String line2, String city, String state, String zip, String country, String regionCode) {

    public ShipToAddress(String line1, String line2, String city, String state, String zip, String country) {
        this(line1, line2, city, state, zip, country, null);
    }

    @Override
    public String toString() {
        return "ShipToAddress[state=" + state + ", zip3="
                + (zip == null || zip.length() < 3 ? zip : zip.substring(0, 3)) + ", country=" + country + "]";
    }
}
