package com.yuanyuan.product.application.listing;

import com.yuanyuan.product.api.ComplianceRulesApi.RuleSetContent;
import com.yuanyuan.product.domain.listing.ContentRules;
import com.yuanyuan.product.domain.listing.RuleBook;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 当前生效的规则（已发布版本，30 秒快照，发布后本实例立即刷新）。没有已发布版本、读库失败或内容不合法都退回上一份能用的（首次为内置规则），发品校验不会因此停摆。
 */
@Component
public class ComplianceRuleBook {

    private static final Logger log = LoggerFactory.getLogger(ComplianceRuleBook.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration TTL = Duration.ofSeconds(30);

    private final JdbcClient jdbc;
    private final Clock clock;
    private volatile RuleBook book = ContentRules.BUILTIN;
    private volatile int version = 0;
    private volatile Instant loadedAt = Instant.EPOCH;

    ComplianceRuleBook(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public RuleBook current() {
        refreshIfStale();
        return book;
    }

    /** 当前生效的规则版本号（0 表示内置规则）。 */
    public int currentVersion() {
        refreshIfStale();
        return version;
    }

    public void invalidate() {
        loadedAt = Instant.EPOCH;
    }

    private void refreshIfStale() {
        if (clock.instant().isBefore(loadedAt.plus(TTL))) {
            return;
        }
        synchronized (this) {
            if (clock.instant().isBefore(loadedAt.plus(TTL))) {
                return;
            }
            try {
                jdbc.sql("SELECT rule_version, content FROM compliance_rule_set WHERE status = 'PUBLISHED'"
                                + " ORDER BY rule_version DESC LIMIT 1")
                        .query((rs, i) -> {
                            RuleSetContent c = JSON.readValue(rs.getString("content"), RuleSetContent.class);
                            book = RuleBook.of(c);
                            version = rs.getInt("rule_version");
                            return 1;
                        })
                        .list();
            } catch (RuntimeException e) {
                log.warn("compliance rules refresh failed, keep the previous rules (version {})", version, e);
            } finally {
                loadedAt = clock.instant();
            }
        }
    }
}
