package com.yuanyuan.trade.api;

/**
 * 收货地址快照（子单 receiver_snapshot），来自用户模块 BuyerApi.addressForOrder；限购与风控按 normalizedHash 识别同一地址。
 * 含明文个人信息：只用于展示给本人与履约，不得写日志、事件与链路（toString 已掩码）。
 *
 * <p>email：用户模块 AddressSnapshot 没有邮箱，取 BuyerApi.getBuyer 的账号邮箱（变更 #24）。
 *
 * @param residential 地址分类（EasyPost 返回，可空）；poBox / military 用于配送限制
 */
public record ReceiverSnapshot(
        String name,
        String phone,
        String email,
        String line1,
        String line2,
        String city,
        String state,
        String zip,
        String country,
        boolean verified,
        boolean poBox,
        boolean military,
        Boolean residential,
        String normalizedHash) {

    @Override
    public String toString() {
        return "ReceiverSnapshot[name=***, phone=***, email=***, line1=***, city=***, state=" + state + ", zip3="
                + (zip == null || zip.length() < 3 ? "***" : zip.substring(0, 3)) + ", country=" + country + "]";
    }
}
