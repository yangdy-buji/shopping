package com.yuanyuan.merchant.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.CooperationMode;
import java.util.List;

/** 商家与店铺查询（用户、商家与权限）。一期只有自营一条数据。 */
public interface MerchantApi {

    /** 自营卖家与店铺（一期唯一）。 */
    long SELF_SELLER_ID = 1L;

    long SELF_SHOP_ID = 1L;

    SellerView getSeller(long sellerId);

    ShopView getShop(long shopId);

    /** @param cooperationMode 合作模式（多商家，变更 iteration-5 #1063） */
    record SellerView(long sellerId, String name, String type, String status, CooperationMode cooperationMode) {

        /** 由平台自己卖给买家（自营或联营）；中国站标“自营”，只有平台入驻商家不是（iteration-5 #1073）。 */
        public boolean selfOperated() {
            return cooperationMode != CooperationMode.MARKETPLACE;
        }
    }

    record ShopView(long shopId, long sellerId, String name, String logoUrl, String status) {}

    // ---------------- 迭代 5 切片 5A：门店（服务券核销地点，变更 iteration-5 #9） ----------------

    /** 卖家的门店（按 id）；activeOnly = true 只返回 ACTIVE。 */
    List<StoreView> listStores(long sellerId, boolean activeOnly);

    /** 按 id 批量取门店（含停用；不存在的不返回）。 */
    List<StoreView> getStores(List<Long> storeIds);

    /** 门店是否可核销：属于该卖家且 ACTIVE（设计 canRedeemAt；一期核销员不绑定门店，按权限）。 */
    boolean canRedeemAt(long sellerId, long storeId);

    /** 新建（id 为空）或按 expectedVersion 修改门店；返回保存后的门店。pickup、instant 为 null 时不改已有的设置。 */
    StoreView saveStore(SaveStoreCommand cmd);

    /**
     * @param state 美国两位州代码；中国为省级名称（与仓库地址同一约定，cn-#47）
     * @param status ACTIVE / DISABLED
     * @param regionCode 中国门店的 6 位行政区划代码；美国为空
     * @param phone 门店电话（公开信息）
     * @param pickup 不为 null
     * @param instant 同城即时配送设置（cn-#170），不为 null
     */
    record StoreView(
            long id,
            long sellerId,
            String name,
            String address,
            String city,
            String state,
            String zip,
            String timezone,
            String status,
            int version,
            String district,
            String regionCode,
            String phone,
            PickupSettings pickup,
            InstantSettings instant) {

        public StoreView(
                long id,
                long sellerId,
                String name,
                String address,
                String city,
                String state,
                String zip,
                String timezone,
                String status,
                int version,
                String district,
                String regionCode,
                String phone,
                PickupSettings pickup) {
            this(
                    id,
                    sellerId,
                    name,
                    address,
                    city,
                    state,
                    zip,
                    timezone,
                    status,
                    version,
                    district,
                    regionCode,
                    phone,
                    pickup,
                    null);
        }

        /** 美国门店的形状（门店自提之前）：没有区县、电话与自提设置。 */
        public StoreView(
                long id,
                long sellerId,
                String name,
                String address,
                String city,
                String state,
                String zip,
                String timezone,
                String status,
                int version) {
            this(id, sellerId, name, address, city, state, zip, timezone, status, version, null, null, null, null);
        }

        public StoreView {
            pickup = pickup == null ? PickupSettings.off() : pickup;
            instant = instant == null ? InstantSettings.OFF : instant;
        }

        /** 一行展示地址：中国地址（有区划代码）按省市区街道连写，直辖市的省市同名只写一次。 */
        public String displayAddress() {
            if (regionCode != null) {
                return state + (city.equals(state) ? "" : city) + (district == null ? "" : district) + address;
            }
            return address + ", " + city + ", " + state + " " + zip;
        }
    }

    record SaveStoreCommand(
            Long id,
            long sellerId,
            String name,
            String address,
            String city,
            String state,
            String zip,
            String timezone,
            String status,
            Integer expectedVersion,
            String district,
            String regionCode,
            String phone,
            PickupSettings pickup,
            InstantSettings instant) {

        public SaveStoreCommand(
                Long id,
                long sellerId,
                String name,
                String address,
                String city,
                String state,
                String zip,
                String timezone,
                String status,
                Integer expectedVersion,
                String district,
                String regionCode,
                String phone,
                PickupSettings pickup) {
            this(
                    id,
                    sellerId,
                    name,
                    address,
                    city,
                    state,
                    zip,
                    timezone,
                    status,
                    expectedVersion,
                    district,
                    regionCode,
                    phone,
                    pickup,
                    null);
        }

        public SaveStoreCommand(
                Long id,
                long sellerId,
                String name,
                String address,
                String city,
                String state,
                String zip,
                String timezone,
                String status,
                Integer expectedVersion) {
            this(
                    id,
                    sellerId,
                    name,
                    address,
                    city,
                    state,
                    zip,
                    timezone,
                    status,
                    expectedVersion,
                    null,
                    null,
                    null,
                    null);
        }
    }

    /**
     * 门店自提设置（cn-#144，设计 24 页 §5）。
     *
     * @param businessHours 营业时间，不为 null（没设为空）
     * @param staffedHours 店员在店时间，须在营业时间内
     * @param warehouseId 关联的发货点（库存仓库编号，只存编号）；自提与快递共用它的库存
     * @param selfServiceEnabled 允许买家自助扫码取件
     * @param prepMinutes 备货时长（分钟，只累计营业时间）；null 取站点缺省 fulfillment.pickup.default-prep-minutes
     * @param note 取货说明（给买家看）
     * @param cutoffTime 每日截单时间：与 readyTime 一起设置时按“当天截单、次日到货”算可取时间，不再用 prepMinutes；都为 null 表示店里有现货
     * @param readyTime 到货日几点后可取
     * @param place 地图位置与照片，不为 null（没设为 {@link StorePlace#NONE}）
     */
    record PickupSettings(
            OpeningHours businessHours,
            OpeningHours staffedHours,
            Long warehouseId,
            boolean enabled,
            boolean selfServiceEnabled,
            Integer prepMinutes,
            String note,
            java.time.LocalTime cutoffTime,
            java.time.LocalTime readyTime,
            StorePlace place) {
        public PickupSettings {
            place = place == null ? StorePlace.NONE : place;
            businessHours = businessHours == null ? OpeningHours.none() : businessHours;
            staffedHours = staffedHours == null ? OpeningHours.none() : staffedHours;
        }

        public PickupSettings(
                OpeningHours businessHours,
                OpeningHours staffedHours,
                Long warehouseId,
                boolean enabled,
                boolean selfServiceEnabled,
                Integer prepMinutes,
                String note) {
            this(businessHours, staffedHours, warehouseId, enabled, selfServiceEnabled, prepMinutes, note, null, null);
        }

        public PickupSettings(
                OpeningHours businessHours,
                OpeningHours staffedHours,
                Long warehouseId,
                boolean enabled,
                boolean selfServiceEnabled,
                Integer prepMinutes,
                String note,
                java.time.LocalTime cutoffTime,
                java.time.LocalTime readyTime) {
            this(
                    businessHours,
                    staffedHours,
                    warehouseId,
                    enabled,
                    selfServiceEnabled,
                    prepMinutes,
                    note,
                    cutoffTime,
                    readyTime,
                    null);
        }

        /** 预计可取时间，结算页、建单与截单判断共用；一直停业返回 null。 */
        public java.time.Instant readyAt(java.time.Instant paidAt, int defaultPrepMinutes, java.time.ZoneId zone) {
            if (cutoffTime != null && readyTime != null) {
                return businessHours.nextDayReady(paidAt, cutoffTime, readyTime, zone);
            }
            int prep = prepMinutes == null ? defaultPrepMinutes : prepMinutes;
            return businessHours.plusOpenTime(paidAt, java.time.Duration.ofMinutes(prep), zone);
        }

        /** 买家可以自己取消到什么时候：可取日前一天的截单时刻，过后门店已向供货商订货；没设截单时间返回 null（不限）。 */
        public java.time.Instant cancelUntil(java.time.Instant readyAt, java.time.ZoneId zone) {
            return readyAt == null || cutoffTime == null || readyTime == null
                    ? null
                    : readyAt.atZone(zone)
                            .toLocalDate()
                            .minusDays(1)
                            .atTime(cutoffTime)
                            .atZone(zone)
                            .toInstant();
        }

        public static PickupSettings off() {
            return new PickupSettings(null, null, null, false, false, null, null);
        }
    }

    /**
     * 门店的地图位置与照片（变更 cn-#151）。
     *
     * @param longitude 经度，gcj02（高德、腾讯地图同一坐标系），6 位小数；与 latitude 一起有或一起没有
     * @param latitude 纬度，gcj02
     * @param photoKeys 照片的对象 key，最多 3 张，第一张是门头照；不为 null
     */
    record StorePlace(java.math.BigDecimal longitude, java.math.BigDecimal latitude, List<String> photoKeys) {

        public static final StorePlace NONE = new StorePlace(null, null, null);

        public StorePlace {
            longitude = degrees(longitude);
            latitude = degrees(latitude);
            photoKeys = photoKeys == null ? List.of() : List.copyOf(photoKeys);
        }

        private static java.math.BigDecimal degrees(java.math.BigDecimal v) {
            return v == null ? null : v.setScale(6, java.math.RoundingMode.HALF_UP);
        }
    }

    /**
     * 门店的同城即时配送设置（变更 cn-#170，设计 24 页 §6）。发货点、营业时间、电话与坐标用门店自提设置里的同一份，不要求开通自提。
     *
     * @param tiers 按距离从近到远的配送费，最后一档的 maxMeters 就是最远配送距离；不为 null
     * @param minAmount 起送价（商品金额）；不限为 null
     * @param prepMinutes 付款后多久能交给骑手（分钟，只累计营业时间）；null 取站点缺省
     */
    record InstantSettings(boolean enabled, List<InstantTier> tiers, Money minAmount, Integer prepMinutes) {

        public static final InstantSettings OFF = new InstantSettings(false, null, null, null);

        public InstantSettings {
            tiers = tiers == null ? List.of() : List.copyOf(tiers);
        }

        /** 这个距离的配送费；超出最远距离为空。 */
        public java.util.Optional<Money> feeFor(int meters) {
            return tiers.stream()
                    .filter(t -> meters <= t.maxMeters())
                    .map(InstantTier::fee)
                    .findFirst();
        }

        public int maxMeters() {
            return tiers.isEmpty() ? 0 : tiers.getLast().maxMeters();
        }
    }

    /** @param maxMeters 不超过这个距离（含）收 fee */
    record InstantTier(int maxMeters, Money fee) {}
}
