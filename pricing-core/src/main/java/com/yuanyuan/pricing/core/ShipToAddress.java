package com.yuanyuan.pricing.core;

/**
 * 计价用收货地址（运费按州 / 邮编、税按完整地址）。含个人信息，只在计价内存中使用，不得写日志或事件。
 * 交易从用户模块 AddressSnapshot 映射；DISPLAY / CART 可只有 zip 或为空。
 */
public record ShipToAddress(String line1, String line2, String city, String state, String zip, String country) {

    @Override
    public String toString() {
        return "ShipToAddress[state=" + state + ", zip3="
                + (zip == null || zip.length() < 3 ? zip : zip.substring(0, 3)) + ", country=" + country + "]";
    }
}
