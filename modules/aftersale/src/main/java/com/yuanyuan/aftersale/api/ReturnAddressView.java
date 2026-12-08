package com.yuanyuan.aftersale.api;

/**
 * 买家自寄退货的收件地址（小程序审计 S3，cn-#60）：退货仓登记的发货地址（同时是退货收件地址，cn-#47）；
 * 没登记时退回仓库地址，此时没有联系人与电话。只在自寄且等待寄回 / 寄回途中时给买家。
 *
 * @param region 中国为省份名，美国为两位州代码
 * @param district 区 / 县（中国地址），美国为空
 */
public record ReturnAddressView(
        String name,
        String phone,
        String country,
        String region,
        String city,
        String district,
        String regionCode,
        String line1,
        String line2,
        String postalCode) {

    @Override
    public String toString() {
        return "ReturnAddressView[region=" + region + ", city=" + city + "]";
    }
}
