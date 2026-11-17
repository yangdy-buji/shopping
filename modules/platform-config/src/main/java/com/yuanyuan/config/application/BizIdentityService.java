package com.yuanyuan.config.application;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.config.api.BizIdentityView;
import com.yuanyuan.config.api.ShipNodeType;
import com.yuanyuan.config.domain.BizIdentityRules;
import com.yuanyuan.config.infrastructure.BizIdentityMapper;
import com.yuanyuan.config.infrastructure.BizIdentityRow;
import com.yuanyuan.spi.BizIdentity;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** 业务身份注册表与解析器（平台 SPI 计划 A2，变更 platform-spi #4–#8）：30 秒快照，规则在 {@link BizIdentityRules}。 */
@Service
class BizIdentityService implements BizIdentityApi {

    /** 根在前（段数少的在前），同层按编码。 */
    static final Comparator<BizIdentityView> TREE_ORDER = Comparator.comparingInt(
                    (BizIdentityView v) -> v.code().split("\\.").length)
            .thenComparing(BizIdentityView::code);

    private final BizIdentityMapper rows;
    private final RefreshingSnapshot<List<BizIdentityView>> snapshot;

    BizIdentityService(BizIdentityMapper rows, Clock clock) {
        this.rows = rows;
        this.snapshot = new RefreshingSnapshot<>(this::load, Duration.ofSeconds(30), clock, List.of());
    }

    private List<BizIdentityView> load() {
        return rows.selectList(null).stream()
                .map(BizIdentityService::view)
                .sorted(TREE_ORDER)
                .toList();
    }

    @Override
    public BizIdentity resolve(long sellerId, FulfillmentType fulfillmentType, ShipNodeType shipNodeType) {
        Map<String, Boolean> active = snapshot.get().stream()
                .collect(Collectors.toUnmodifiableMap(BizIdentityView::code, BizIdentityView::active));
        return BizIdentityRules.resolve(sellerId, fulfillmentType, shipNodeType, active);
    }

    @Override
    public boolean exists(String code) {
        return snapshot.get().stream().anyMatch(v -> v.code().equals(code));
    }

    @Override
    public List<BizIdentityView> list() {
        return snapshot.get();
    }

    private static BizIdentityView view(BizIdentityRow r) {
        return new BizIdentityView(
                r.code,
                r.name,
                r.parentCode,
                r.status,
                r.version == null ? 1 : r.version,
                r.updatedAt == null ? null : r.updatedAt.toInstant(ZoneOffset.UTC));
    }
}
