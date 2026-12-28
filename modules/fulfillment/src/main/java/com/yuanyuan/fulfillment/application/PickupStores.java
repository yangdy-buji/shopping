package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.PickupApi;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.api.MerchantApi.PickupSettings;
import com.yuanyuan.merchant.api.MerchantApi.StoreView;
import com.yuanyuan.merchant.api.OpeningHours;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** 可自提门店（变更 cn-#144）。库存是否够由交易按 {@code warehouseId} 向库存预演。 */
@Service
class PickupStores implements PickupApi {

    /** 总开关：关闭后不能再下自提单。 */
    static final String FLAG = "fulfillment.pickup";

    static final String DEFAULT_PREP_MINUTES = "fulfillment.pickup.default-prep-minutes";
    static final String SELF_MAX_AMOUNT = "fulfillment.pickup.self-max-amount";

    private final MerchantApi merchants;
    private final FeatureFlags flags;
    private final SysConfig config;

    PickupStores(MerchantApi merchants, FeatureFlags flags, SysConfig config) {
        this.merchants = merchants;
        this.flags = flags;
        this.config = config;
    }

    @Override
    public List<PickupStore> stores(long sellerId, Instant paidAt) {
        return SiteContext.chinaSite() && flags.isOn(FLAG) ? enabled(sellerId, paidAt) : List.of();
    }

    List<PickupStore> enabled(long sellerId, Instant paidAt) {
        List<PickupStore> out = new ArrayList<>();
        for (StoreView s : merchants.listStores(sellerId, true)) {
            PickupSettings p = s.pickup();
            if (!p.enabled() || p.warehouseId() == null) {
                continue;
            }
            int prep = p.prepMinutes() != null ? p.prepMinutes() : config.getInt(DEFAULT_PREP_MINUTES, 120);
            Instant ready = p.businessHours().plusOpenTime(paidAt, Duration.ofMinutes(prep), ZoneId.of(s.timezone()));
            // 一直停业：没有能备好的时间，不提供
            if (ready == null) {
                continue;
            }
            out.add(new PickupStore(
                    s.id(),
                    s.name(),
                    s.address(),
                    s.city(),
                    s.state(),
                    s.district(),
                    s.regionCode(),
                    s.zip(),
                    s.phone(),
                    hours(p.businessHours()),
                    hours(p.staffedHours()),
                    p.businessHours().closedDates().stream()
                            .sorted()
                            .map(LocalDate::toString)
                            .toList(),
                    p.warehouseId(),
                    ready,
                    p.selfServiceEnabled(),
                    Money.of(config.getString(SELF_MAX_AMOUNT, "500"), SiteContext.currency()),
                    p.note()));
        }
        return out;
    }

    private static Map<String, List<String>> hours(OpeningHours h) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        h.weekly().forEach((day, ranges) -> {
            if (!ranges.isEmpty()) {
                out.put(
                        day.name(),
                        ranges.stream().map(r -> r.open() + "-" + r.close()).toList());
            }
        });
        return out;
    }
}
