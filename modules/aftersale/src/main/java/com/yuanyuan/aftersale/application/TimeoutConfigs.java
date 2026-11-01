package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.domain.TimeoutRules;
import com.yuanyuan.aftersale.domain.TimeoutRules.Rule;
import com.yuanyuan.aftersale.infrastructure.AftersaleMiscMapper;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.TimeoutConfigRow;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** 节点超时配置（aftersale_timeout_config，管理后台可改，读库即生效）。 */
@Component
class TimeoutConfigs {

    private final AftersaleMiscMapper misc;

    TimeoutConfigs(AftersaleMiscMapper misc) {
        this.misc = misc;
    }

    List<Rule> rules() {
        return misc.timeoutConfigs().stream()
                .map(r -> new Rule(r.aftersaleType, r.node, r.subNode, r.timeoutMinutes, r.timeoutAction))
                .toList();
    }

    Optional<Rule> match(String type, String node, String subNode) {
        return TimeoutRules.match(rules(), type, node, subNode == null ? TimeoutRules.ANY : subNode);
    }

    /** 节点截止时间；未配置的节点为空（不超时）。 */
    Instant deadline(String type, String node, String subNode, Instant from) {
        return match(type, node, subNode)
                .map(r -> TimeoutRules.deadline(r, from))
                .orElse(null);
    }

    List<TimeoutConfigRow> rows() {
        return misc.timeoutConfigs();
    }
}
