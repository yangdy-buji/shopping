package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.unit.Units;
import com.yuanyuan.fulfillment.api.FulfillmentApi.EstimateWarehouse;
import com.yuanyuan.fulfillment.infrastructure.ShipFromAddressMapper;
import com.yuanyuan.fulfillment.infrastructure.ShipFromAddressRow;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.GeoRegionApi;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 中国站用当前物流提供方给的预计送达（cn-#126）。同一时间只有一个当前提供方（{@code ChannelLogisticsApi.siteProvider}）：它声明了预计送达能力
 * （顺丰）才查，没有这项能力（快递鸟）就按平台时效表估算，不去问别的提供方。按发货市、收货市、揽收日、重量档查一次，结果缓存在 Redis。
 *
 * <p>任何一步不成立都返回空，由调用方回退“仓到省份天数”，不影响试算与下单：当前提供方没有这项能力、不是平台自营仓发货、收货地只到省、
 * 发货地识别不出城市、Redis 不可用、超时、报错、没有结果、结果不合理。
 *
 * <ul>
 *   <li>揽收时间 = 平台算出的发货日（截单、备货天数、节假日）的固定钟点（{@link #PICKUP_TIME}），与查询时刻无关，所以同一天的缓存对所有人都成立
 *   <li>没有结果与失败也缓存（时间短）；一次请求里失败一次就不再查别的仓，免得多件商品逐个等超时
 *   <li>Redis 不可用时直接回退，不绕过缓存去查顺丰
 * </ul>
 */
@Component
class CarrierDeliveryTimes {

    /** 揽收钟点（发货仓当地），HH:mm。 */
    static final String PICKUP_TIME = "fulfillment.carrier-delivery-time.pickup-time";

    static final String CACHE_TTL = "fulfillment.carrier-delivery-time.cache-ttl";
    static final String FAILURE_TTL = "fulfillment.carrier-delivery-time.failure-ttl";
    /** 离发货日超过这么多天的结果当作无效。 */
    static final String MAX_DAYS = "fulfillment.carrier-delivery-time.max-days";

    static final Lookup NONE = (w, shipBy) -> Optional.empty();

    /** 重量档上限（千克）：按档的上限查，档要少，缓存才有用。 */
    private static final int[] WEIGHT_KG = {1, 3, 5, 10, 20, 30};

    private static final String NO_RESULT = "-";
    private static final Logger log = LoggerFactory.getLogger(CarrierDeliveryTimes.class);

    private final ChannelLogisticsApi channel;
    private final SysConfig config;
    private final GeoRegionApi regions;
    private final ShipFromAddressMapper shipFrom;
    private final WarehouseAdminApi warehouses;
    private final StringRedisTemplate redis;

    CarrierDeliveryTimes(
            ChannelLogisticsApi channel,
            SysConfig config,
            GeoRegionApi regions,
            ShipFromAddressMapper shipFrom,
            WarehouseAdminApi warehouses,
            StringRedisTemplate redis) {
        this.channel = channel;
        this.config = config;
        this.regions = regions;
        this.shipFrom = shipFrom;
        this.warehouses = warehouses;
        this.redis = redis;
    }

    /** 承运商给的送达日期（收货地业务日）。 */
    record Window(String carrierCode, LocalDate earliest, LocalDate latest) {}

    /** 一次试算内的查询（同一收货地）。 */
    @FunctionalInterface
    interface Lookup {
        Optional<Window> find(EstimateWarehouse warehouse, LocalDate shipBy);
    }

    record City(String province, String city) {}

    /** 开始一次试算；当前提供方不能查预计送达或收货地只到省时返回 {@link #NONE}。 */
    Lookup lookup(String shipToRegionCode) {
        try {
            String provider = channel.siteProvider();
            if (!channel.estimatesDeliveryTime(provider)) {
                return NONE;
            }
            City to = city(shipToRegionCode).orElse(null);
            return to == null ? NONE : new Session(provider, to);
        } catch (RuntimeException e) {
            log.warn("carrier delivery time skipped: {}", e.toString());
            return NONE;
        }
    }

    private final class Session implements Lookup {
        private final String provider;
        private final City to;
        private final Map<Long, Optional<City>> origins = new HashMap<>();
        private final Map<String, Optional<Window>> found = new HashMap<>();
        private boolean broken;

        Session(String provider, City to) {
            this.provider = provider;
            this.to = to;
        }

        @Override
        public Optional<Window> find(EstimateWarehouse w, LocalDate shipBy) {
            if (broken || !w.carrierEstimate()) {
                return Optional.empty();
            }
            try {
                City from = origins.computeIfAbsent(w.warehouseId(), CarrierDeliveryTimes.this::origin)
                        .orElse(null);
                if (from == null) {
                    return Optional.empty();
                }
                int kg = weightStep(w.weightLb());
                LocalTime pickup = pickupTime();
                String key = "ful:carrier-eta:%s:%s|%s>%s|%s:%sT%s:%d"
                        .formatted(
                                provider, from.province(), from.city(), to.province(), to.city(), shipBy, pickup, kg);
                Optional<Window> known = found.get(key);
                if (known == null) {
                    known = cachedOrQuery(key, w, from, shipBy, pickup, kg);
                    found.put(key, known);
                }
                return known;
            } catch (RuntimeException e) {
                // 任何异常（含 Redis 不可用）都回退仓到省份天数
                broken = true;
                log.warn("carrier delivery time unavailable, falling back: {}", e.toString());
                return Optional.empty();
            }
        }

        private Optional<Window> cachedOrQuery(
                String key, EstimateWarehouse w, City from, LocalDate shipBy, LocalTime pickup, int kg) {
            String cached = redis.opsForValue().get(key);
            if (cached != null) {
                return decode(cached);
            }
            Instant pickupAt = shipBy.atTime(pickup)
                    .atZone(FulfillmentService.zoneOf(w.timezone()))
                    .toInstant();
            Optional<Window> result;
            try {
                result = channel.estimateDeliveryTime(
                                provider,
                                new ChannelLogisticsApi.DeliveryTimeQuery(
                                        from.province(),
                                        from.city(),
                                        to.province(),
                                        to.city(),
                                        pickupAt,
                                        Units.gramsToOunces(BigDecimal.valueOf(kg * 1000L))))
                        .map(t -> new Window(
                                t.carrierCode(),
                                LocalDate.ofInstant(t.earliest(), SiteContext.businessZone()),
                                LocalDate.ofInstant(t.latest(), SiteContext.businessZone())))
                        .filter(t -> plausible(t, shipBy));
            } catch (RuntimeException e) {
                redis.opsForValue().set(key, NO_RESULT, failureTtl());
                throw e;
            }
            redis.opsForValue()
                    .set(
                            key,
                            result.map(CarrierDeliveryTimes::encode).orElse(NO_RESULT),
                            result.isPresent()
                                    ? positive(
                                            config.getDuration(CACHE_TTL, Duration.ofHours(12)), Duration.ofHours(12))
                                    : failureTtl());
            return result;
        }
    }

    private boolean plausible(Window t, LocalDate shipBy) {
        boolean ok = !t.earliest().isBefore(shipBy)
                && !t.latest().isBefore(t.earliest())
                && !t.latest().isAfter(shipBy.plusDays(config.getInt(MAX_DAYS, 30)));
        if (!ok) {
            log.warn(
                    "carrier delivery time ignored: shipBy={} earliest={} latest={}", shipBy, t.earliest(), t.latest());
        }
        return ok;
    }

    private Duration failureTtl() {
        return positive(config.getDuration(FAILURE_TTL, Duration.ofMinutes(2)), Duration.ofMinutes(2));
    }

    private static Duration positive(Duration d, Duration fallback) {
        return d == null || d.isNegative() || d.isZero() ? fallback : d;
    }

    private LocalTime pickupTime() {
        try {
            return LocalTime.parse(config.getString(PICKUP_TIME, "18:00").trim());
        } catch (DateTimeException e) {
            log.warn("invalid {}, using 18:00", PICKUP_TIME);
            return LocalTime.of(18, 0);
        }
    }

    static String encode(Window w) {
        return w.carrierCode() + "," + w.earliest() + "," + w.latest();
    }

    static Optional<Window> decode(String s) {
        String[] p = s.split(",");
        return p.length == 3
                ? Optional.of(new Window(p[0], LocalDate.parse(p[1]), LocalDate.parse(p[2])))
                : Optional.empty();
    }

    /** 重量所在的档（千克）：不知道重量按最小档，超过最大档按最大档。 */
    static int weightStep(BigDecimal weightLb) {
        if (weightLb == null) {
            return WEIGHT_KG[0];
        }
        BigDecimal kg = Units.poundsToGrams(weightLb).movePointLeft(3);
        for (int step : WEIGHT_KG) {
            if (kg.compareTo(BigDecimal.valueOf(step)) <= 0) {
                return step;
            }
        }
        return WEIGHT_KG[WEIGHT_KG.length - 1];
    }

    /**
     * 区划代码所在的市；只到省时为空。直辖市的区直接挂在省级下，省级代码就算到市。区划服务对只到省的代码也会把省名填进 city，
     * 所以用“市名与省名相同”认出它，再用直辖市代码放行。
     */
    private Optional<City> city(String regionCode) {
        if (regionCode == null || regionCode.isBlank()) {
            return Optional.empty();
        }
        return regions.path(regionCode)
                .filter(p -> p.province() != null && p.city() != null)
                .filter(p -> !p.province().equals(p.city()) || municipality(p.code()))
                .map(p -> new City(p.province(), p.city()));
    }

    private static boolean municipality(String code) {
        return code.startsWith("11") || code.startsWith("12") || code.startsWith("31") || code.startsWith("50");
    }

    /** 发货市：先看发货地址设置，没登记用仓库自己的地址；有区划代码按代码取标准名称，否则用填写的省市。 */
    private Optional<City> origin(long warehouseId) {
        ShipFromAddressRow s =
                shipFrom.selectOne(new QueryWrapper<ShipFromAddressRow>().eq("warehouse_id", warehouseId));
        if (s != null) {
            return city(s.regionCode).or(() -> named(s.state, s.city));
        }
        return warehouses.listWarehouses(MerchantApi.SELF_SELLER_ID).stream()
                .filter(w -> w.id() == warehouseId && w.address() != null)
                .findFirst()
                .flatMap(w -> city(w.address().regionCode())
                        .or(() -> named(w.address().state(), w.address().city())));
    }

    private static Optional<City> named(String province, String city) {
        return province == null || province.isBlank() || city == null || city.isBlank()
                ? Optional.empty()
                : Optional.of(new City(province.trim(), city.trim()));
    }
}
