package com.yuanyuan.selection.application;

import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.selection.infrastructure.SelectionRepository;
import com.yuanyuan.selection.infrastructure.SelectionRepository.SignalRow;
import com.yuanyuan.spi.trend.Evidence;
import com.yuanyuan.spi.trend.TrendSignal;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 契约信号 → sel_signal 行（证据与商品提示存 JSON；原始值 4 位小数）。 */
@Component
class SignalWriter {

    private final SelectionRepository repo;
    private final IdGenerator ids;
    private final JsonMapper json = JsonMapper.builder().build();

    SignalWriter(SelectionRepository repo, IdGenerator ids) {
        this.repo = repo;
        this.ids = ids;
    }

    /** 写入（同一来源、业务日、去重键已有即跳过）；返回新插入条数。须在调用方的事务里。 */
    int write(String sourceCode, LocalDate bizDate, List<TrendSignal> signals, long createdBy, LocalDateTime now) {
        int n = 0;
        for (TrendSignal s : signals) {
            if (repo.insertSignal(row(sourceCode, bizDate, s, createdBy), now)) {
                n++;
            }
        }
        return n;
    }

    SignalRow row(String sourceCode, LocalDate bizDate, TrendSignal s, long createdBy) {
        List<Map<String, String>> evidence =
                s.evidence().stream().map(SignalWriter::evidence).toList();
        String product = s.product()
                .map(p -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("title", p.title());
                    p.imageUrl().ifPresent(v -> m.put("imageUrl", v));
                    p.url().ifPresent(v -> m.put("url", v));
                    p.observedPrice()
                            .ifPresent(v -> m.put("observedPrice", v.amount().toPlainString() + " " + v.currency()));
                    return json.writeValueAsString(m);
                })
                .orElse(null);
        return new SignalRow(
                ids.nextId(),
                sourceCode,
                bizDate,
                s.dedupKey(),
                s.kind().name(),
                s.subject(),
                s.categoryHint()
                        .map(c -> c.length() > 128 ? c.substring(0, 128) : c)
                        .orElse(null),
                s.metricType().name(),
                BigDecimal.valueOf(s.rawValue()).setScale(4, RoundingMode.HALF_UP),
                s.growth()
                        .map(g -> BigDecimal.valueOf(g).setScale(4, RoundingMode.HALF_UP))
                        .orElse(null),
                json.writeValueAsString(evidence),
                product,
                s.region(),
                utc(s.observedAt()),
                utc(s.window().from()),
                utc(s.window().to()),
                createdBy);
    }

    private static Map<String, String> evidence(Evidence e) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("url", e.url());
        m.put("title", e.title());
        m.put("publisher", e.publisher());
        m.put("excerpt", e.excerpt());
        return m;
    }

    static LocalDateTime utc(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
