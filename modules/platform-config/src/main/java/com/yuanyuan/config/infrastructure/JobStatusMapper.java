package com.yuanyuan.config.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface JobStatusMapper extends BaseMapper<JobStatusRow> {

    /** 登记（重启不清运行状态；registered_at 只在首次写入）。 */
    @Insert("INSERT INTO job_status (job, schedule, period_seconds, manual_allowed, active, registered_at, updated_at)"
            + " VALUES (#{job}, #{schedule}, #{period}, #{manual}, 1, #{now}, #{now})"
            + " ON DUPLICATE KEY UPDATE schedule = VALUES(schedule), period_seconds = VALUES(period_seconds),"
            + " manual_allowed = VALUES(manual_allowed), active = 1, updated_at = VALUES(updated_at)")
    int upsertRegistration(
            @Param("job") String job,
            @Param("schedule") String schedule,
            @Param("period") long periodSeconds,
            @Param("manual") boolean manualAllowed,
            @Param("now") LocalDateTime now);

    /** 一次运行结束：当日计数按业务日归零后累加（任务名未登记时不写）。 */
    @Update("<script>UPDATE job_status SET"
            + " last_started_at = #{started}, last_finished_at = #{finished}, last_duration_ms = #{duration},"
            + " last_result = #{result}, last_error = #{error},"
            + " <if test='ok'>last_success_at = #{finished}, consecutive_failures = 0,</if>"
            + " <if test='!ok'>consecutive_failures = consecutive_failures + 1,</if>"
            + " success_today = IF(stat_day &lt;=&gt; #{day}, success_today, 0) + #{okInc},"
            + " failure_today = IF(stat_day &lt;=&gt; #{day}, failure_today, 0) + #{failInc},"
            + " max_duration_today_ms = GREATEST(IF(stat_day &lt;=&gt; #{day}, max_duration_today_ms, 0), #{duration}),"
            + " <if test='processed != null'>processed_today = IF(stat_day &lt;=&gt; #{day}, IFNULL(processed_today, 0), 0) + #{processed},"
            + " last_processed = #{processed},</if>"
            + " <if test='processed == null'>processed_today = IF(stat_day &lt;=&gt; #{day}, processed_today, IF(processed_today IS NULL, NULL, 0)),</if>"
            + " items_failed_today = IF(stat_day &lt;=&gt; #{day}, items_failed_today, 0) + #{itemsFailed},"
            + " stat_day = #{day}, updated_at = #{finished}"
            + " WHERE job = #{job}</script>")
    int recordFinished(
            @Param("job") String job,
            @Param("started") LocalDateTime started,
            @Param("finished") LocalDateTime finished,
            @Param("duration") long durationMs,
            @Param("result") String result,
            @Param("error") String error,
            @Param("ok") boolean ok,
            @Param("okInc") int okInc,
            @Param("failInc") int failInc,
            @Param("day") LocalDate businessDay,
            @Param("processed") Long processed,
            @Param("itemsFailed") long itemsFailed);

    /** 锁住任务行，串行化“同一任务只能有一个排队或执行中的手动执行”的判定。 */
    @Select("SELECT * FROM job_status WHERE job = #{job} FOR UPDATE")
    JobStatusRow lock(@Param("job") String job);

    /** 本次 worker 清单之外的任务不再展示（历史行保留）。 */
    @Update("<script>UPDATE job_status SET active = 0, updated_at = #{now} WHERE active = 1 AND job NOT IN"
            + " <foreach collection='names' item='n' open='(' separator=',' close=')'>#{n}</foreach></script>")
    int retireOthers(@Param("names") java.util.Collection<String> names, @Param("now") LocalDateTime now);
}
