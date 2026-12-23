package com.yuanyuan.inventory.application;

import com.yuanyuan.inventory.api.ShippingZoneQueryApi;
import com.yuanyuan.inventory.domain.ZoneEstimator;
import com.yuanyuan.inventory.infrastructure.SourcingMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * 运费分区与邮编所属州：shipping_zone 优先，查不到按州中心点距离退化（ZoneEstimator）。zip3_region 为静态种子数据，
 * 读到的结果在进程内缓存（约 1000 行）。
 */
@Service
class ShippingZoneService implements ShippingZoneQueryApi {

    private final SourcingMapper mapper;
    private final Map<String, Optional<String>> states = new ConcurrentHashMap<>();

    ShippingZoneService(SourcingMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public int zone(String originZip, String destZip) {
        String o = zip3(originZip);
        String d = zip3(destZip);
        if (o == null || d == null) {
            return ZoneEstimator.UNKNOWN;
        }
        Integer z = mapper.zone(o, d);
        if (z != null) {
            return z;
        }
        return ZoneEstimator.zone(stateOfZip3(o), stateOfZip3(d));
    }

    @Override
    public String stateOfZip(String zip) {
        String z = zip3(zip);
        return z == null ? null : stateOfZip3(z);
    }

    @Override
    public Integer provinceTransitDays(long warehouseId, String regionCode) {
        if (regionCode == null || !regionCode.matches("\\d{2,6}")) {
            return null;
        }
        return mapper.provinceTransit(List.of(warehouseId), regionCode.substring(0, 2)).stream()
                .findFirst()
                .map(r -> r.transitDays)
                .orElse(null);
    }

    private String stateOfZip3(String zip3) {
        return states.computeIfAbsent(zip3, k -> Optional.ofNullable(mapper.stateOfZip3(k)))
                .orElse(null);
    }

    static String zip3(String zip) {
        if (zip == null) {
            return null;
        }
        String z = zip.trim();
        if (z.length() < 3
                || !Character.isDigit(z.charAt(0))
                || !Character.isDigit(z.charAt(1))
                || !Character.isDigit(z.charAt(2))) {
            return null;
        }
        return z.substring(0, 3);
    }
}
