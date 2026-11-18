package com.yuanyuan.spi.supply;

/**
 * 收货地址（买家地址或平台仓 / 集运仓地址）。含个人信息：{@link #toString()} 只输出州、国家与邮编前 3 位，包不得把它写进日志、异常消息或
 * {@link AdapterState}。
 *
 * @param name 收件人
 * @param phone 电话（可空）
 * @param email 邮箱（可空；部分供应商必填，平台可传中转邮箱）
 * @param line1 地址行 1
 * @param line2 地址行 2（可空）
 * @param city 城市
 * @param state 州 / 省（两位代码）
 * @param postalCode 邮编
 * @param country 国家（ISO 3166-1 alpha-2）
 */
public record ShipTo(
        String name,
        String phone,
        String email,
        String line1,
        String line2,
        String city,
        String state,
        String postalCode,
        String country) {

    public ShipTo {
        Models.text(name, "shipTo.name");
        Models.text(line1, "shipTo.line1");
        Models.text(city, "shipTo.city");
        Models.text(postalCode, "shipTo.postalCode");
        Models.text(country, "shipTo.country");
        phone = Models.orEmpty(phone);
        email = Models.orEmpty(email);
        line2 = Models.orEmpty(line2);
        state = Models.orEmpty(state);
    }

    @Override
    public String toString() {
        String zip3 = postalCode.length() > 3 ? postalCode.substring(0, 3) + "**" : "***";
        return "ShipTo[state=" + state + ", country=" + country + ", postalCode=" + zip3 + "]";
    }
}
