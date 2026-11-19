package com.yuanyuan.search.infrastructure;

import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** search_query_stat：按天累加（每个 web 实例定期刷入自己的缓冲）与报表聚合。 */
@Mapper
public interface SearchQueryStatMapper {

    record StatDelta(LocalDate bizDate, String query, int searchCount, int zeroResultCount, int clickCount) {}

    /** 聚合结果（字段名与 SQL 别名一致，MyBatis 按构造函数参数顺序映射）。 */
    record QueryAgg(String query, long searchCount, long zeroResultCount, long clickCount) {}

    @Insert("""
            <script>
            INSERT INTO search_query_stat (biz_date, `query`, search_count, zero_result_count, click_count) VALUES
            <foreach collection="rows" item="r" separator=",">
              (#{r.bizDate}, #{r.query}, #{r.searchCount}, #{r.zeroResultCount}, #{r.clickCount})
            </foreach>
            ON DUPLICATE KEY UPDATE
              search_count = search_count + VALUES(search_count),
              zero_result_count = zero_result_count + VALUES(zero_result_count),
              click_count = click_count + VALUES(click_count)
            </script>
            """)
    int accumulate(@Param("rows") List<StatDelta> rows);

    /** 逐日统计行（平台 SPI 计划 X1）。 */
    record DayRow(LocalDate bizDate, String query, long searchCount, long zeroResultCount, long clickCount) {}

    /** 区间内搜索次数最多的前 limit 个词的逐日行。 */
    @Select("""
            SELECT s.biz_date AS bizDate, s.`query` AS query, s.search_count AS searchCount,
                   s.zero_result_count AS zeroResultCount, s.click_count AS clickCount
              FROM search_query_stat s
              JOIN (SELECT `query` FROM search_query_stat
                     WHERE biz_date BETWEEN #{from} AND #{to}
                     GROUP BY `query`
                     ORDER BY SUM(search_count) DESC, `query` ASC
                     LIMIT #{limit}) t ON t.`query` = s.`query`
             WHERE s.biz_date BETWEEN #{from} AND #{to}
             ORDER BY s.`query`, s.biz_date
            """)
    List<DayRow> dailyTop(@Param("from") LocalDate from, @Param("to") LocalDate to, @Param("limit") int limit);

    /** 区间内按查询词汇总；zeroOnly 时只含最终零结果次数大于 0 的词。 */
    @Select("""
            <script>
            SELECT `query` AS query, SUM(search_count) AS searchCount, SUM(zero_result_count) AS zeroResultCount,
                   SUM(click_count) AS clickCount
              FROM search_query_stat
             WHERE biz_date BETWEEN #{from} AND #{to}
             GROUP BY `query`
             <if test="zeroOnly">HAVING SUM(zero_result_count) &gt; 0</if>
             ORDER BY <if test="zeroOnly">zeroResultCount DESC,</if> searchCount DESC, `query` ASC
             LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<QueryAgg> report(
            @Param("from") LocalDate from,
            @Param("to") LocalDate to,
            @Param("zeroOnly") boolean zeroOnly,
            @Param("limit") int limit,
            @Param("offset") long offset);

    @Select("""
            <script>
            SELECT COUNT(*) FROM (
              SELECT `query` FROM search_query_stat
               WHERE biz_date BETWEEN #{from} AND #{to}
               GROUP BY `query`
               <if test="zeroOnly">HAVING SUM(zero_result_count) &gt; 0</if>
            ) t
            </script>
            """)
    long reportCount(@Param("from") LocalDate from, @Param("to") LocalDate to, @Param("zeroOnly") boolean zeroOnly);

    /** 热搜候选：次数不低于下限、最终零结果不超过一半。 */
    @Select("""
            SELECT `query` AS query, SUM(search_count) AS searchCount, SUM(zero_result_count) AS zeroResultCount,
                   SUM(click_count) AS clickCount
              FROM search_query_stat
             WHERE biz_date >= #{from}
             GROUP BY `query`
            HAVING SUM(search_count) >= #{minCount} AND SUM(zero_result_count) * 2 < SUM(search_count)
             ORDER BY searchCount DESC, `query` ASC
             LIMIT #{limit}
            """)
    List<QueryAgg> hotCandidates(
            @Param("from") LocalDate from, @Param("minCount") int minCount, @Param("limit") int limit);

    @Delete("DELETE FROM search_query_stat WHERE biz_date < #{before} LIMIT 5000")
    int purgeBefore(@Param("before") LocalDate before);
}
