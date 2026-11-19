package com.yuanyuan.search.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.search.api.SearchQueryStatsApi;
import com.yuanyuan.search.infrastructure.SearchQueryStatMapper;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Service;

/** {@link SearchQueryStatsApi} 实现（平台 SPI 计划 X1）。 */
@Service
class SearchQueryStatsService implements SearchQueryStatsApi {

    static final long MAX_DAYS = 92;

    private final SearchQueryStatMapper mapper;

    SearchQueryStatsService(SearchQueryStatMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<QueryDayStat> queryStats(LocalDate from, LocalDate to, int limit) {
        if (from == null || to == null || to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "search.queryStatsRange"));
        }
        int n = Math.max(1, Math.min(MAX_QUERIES, limit));
        return mapper.dailyTop(from, to, n).stream()
                .map(r ->
                        new QueryDayStat(r.bizDate(), r.query(), r.searchCount(), r.zeroResultCount(), r.clickCount()))
                .toList();
    }
}
