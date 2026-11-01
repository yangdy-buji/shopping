package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.user.api.RiskApi.BlockType;
import com.yuanyuan.user.domain.RiskValues;
import com.yuanyuan.user.infrastructure.RiskBlocklistMapper;
import com.yuanyuan.user.infrastructure.RiskBlocklistRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 黑名单查询：一次按哈希 IN 查出生效中（ACTIVE 且未到期，读时判定）的记录，再按类型配对。 */
@Component
class RiskBlocklist {

    private final RiskBlocklistMapper mapper;
    private final SecurityKeys keys;
    private final Clock clock;

    RiskBlocklist(RiskBlocklistMapper mapper, SecurityKeys keys, Clock clock) {
        this.mapper = mapper;
        this.keys = keys;
        this.clock = clock;
    }

    /** @param normalized 各类型已规范化的值 */
    Set<BlockType> hits(Map<BlockType, String> normalized) {
        if (normalized.isEmpty()) {
            return Set.of();
        }
        Map<String, BlockType> byHash = new HashMap<>();
        for (Map.Entry<BlockType, String> e : normalized.entrySet()) {
            byHash.put(RiskValues.hash(keys.hmacKey(), e.getKey(), e.getValue()), e.getKey());
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        List<RiskBlocklistRow> rows = mapper.selectList(new QueryWrapper<RiskBlocklistRow>()
                .select("`type`", "value_hash")
                .in("value_hash", new ArrayList<>(byHash.keySet()))
                .eq("status", "ACTIVE")
                .and(w -> w.isNull("expires_at").or().gt("expires_at", now)));
        Set<BlockType> hits = EnumSet.noneOf(BlockType.class);
        for (RiskBlocklistRow r : rows) {
            BlockType t = byHash.get(r.valueHash);
            if (t != null && t.name().equals(r.type)) {
                hits.add(t);
            }
        }
        return hits;
    }
}
