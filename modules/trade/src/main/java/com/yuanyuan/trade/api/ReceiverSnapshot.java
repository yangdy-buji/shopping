package com.yuanyuan.trade.api;

import java.math.BigDecimal;

/**
 * 收货地址快照（子单 receiver_snapshot），来自用户模块 BuyerApi.addressForOrder；限购与风控按 normalizedHash 识别同一地址。
 * 含明文个人信息：只用于展示给本人与履约，不得写日志、事件与链路（toString 已掩码）。
 *
 * <p>email：用户模块 AddressSnapshot 没有邮箱，取 BuyerApi.getBuyer 的账号邮箱（变更 #24）。
 *
 * <p>中国站（设计 §5.5，变更 cn-#6、cn-#24）：state 为省级名称，district 为区县，regionCode 为 6 位行政区划代码；美国站两者为空。
 * 旧快照 JSON（下单快照、Redis 结算快照、改地址密文）没有这两个键，读出为空。
 *
 * @param longitude 买家标的地图位置（gcj02，cn-#170），即时配送给骑手用；没标为空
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
        String normalizedHash,
        String district,
        String regionCode,
        BigDecimal longitude,
        BigDecimal latitude) {

    /** 没有地图位置的地址。 */
    public ReceiverSnapshot(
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
            String normalizedHash,
            String district,
            String regionCode) {
        this(
                name,
                phone,
                email,
                line1,
                line2,
                city,
                state,
                zip,
                country,
                verified,
                poBox,
                military,
                residential,
                normalizedHash,
                district,
                regionCode,
                null,
                null);
    }

    /** 美国地址的形状（中国站之前的 14 参）：区县与区划代码为空。 */
    public ReceiverSnapshot(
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
        this(
                name,
                phone,
                email,
                line1,
                line2,
                city,
                state,
                zip,
                country,
                verified,
                poBox,
                military,
                residential,
                normalizedHash,
                null,
                null);
    }

    @Override
    public String toString() {
        return "ReceiverSnapshot[name=***, phone=***, email=***, line1=***, city=***, state=" + state + ", zip3="
                + (zip == null || zip.length() < 3 ? "***" : zip.substring(0, 3)) + ", country=" + country + "]";
    }
}
