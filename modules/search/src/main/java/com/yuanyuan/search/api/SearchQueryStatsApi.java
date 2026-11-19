package com.yuanyuan.search.api;

import java.time.LocalDate;
import java.util.List;

/**
 * 站内搜索词的按天统计（平台 SPI 计划 X1：选品站内热度来源只读；复用 {@code search_query_stat}，不含买家信息）。后台报表仍是
 * {@code SearchOpsAdminApi.queryReport}。没有放进 {@link SearchApi}：买家端接口有测试替身实现它，只读统计单独一个接口。
 */
public interface SearchQueryStatsApi {

    /** 单次最多取多少个查询词。 */
    int MAX_QUERIES = 500;

    /**
     * 业务日 [from, to]（含两端，最多 92 天）内搜索次数最多的前 {@code limit} 个词的逐日统计（按词、日期升序；某天没有记录的不补 0）。
     */
    List<QueryDayStat> queryStats(LocalDate from, LocalDate to, int limit);

    /**
     * @param bizDate 业务日（America/Los_Angeles）
     * @param query 归一化后的查询词
     */
    record QueryDayStat(LocalDate bizDate, String query, long searchCount, long zeroResultCount, long clickCount) {}
}
