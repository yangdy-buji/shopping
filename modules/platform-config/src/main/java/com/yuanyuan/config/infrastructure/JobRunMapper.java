package com.yuanyuan.config.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface JobRunMapper extends BaseMapper<JobRunRow> {

    @Update("UPDATE job_run SET status = 'RUNNING', started_at = #{now} WHERE id = #{id} AND status = 'PENDING'")
    int claim(@Param("id") long id, @Param("now") LocalDateTime now);

    @Update("UPDATE job_run SET status = #{status}, error = #{error}, finished_at = #{now},"
            + " duration_ms = TIMESTAMPDIFF(MICROSECOND, started_at, #{now}) DIV 1000"
            + " WHERE id = #{id} AND status = 'RUNNING'")
    int finish(
            @Param("id") long id,
            @Param("status") String status,
            @Param("error") String error,
            @Param("now") LocalDateTime now);

    @Update("UPDATE job_run SET status = 'EXPIRED', finished_at = #{now}, error = 'NOT_CLAIMED'"
            + " WHERE status = 'PENDING' AND requested_at < #{before}")
    int expirePending(@Param("before") LocalDateTime before, @Param("now") LocalDateTime now);

    @Update("UPDATE job_run SET status = 'FAILED', finished_at = #{now}, error = 'WORKER_LOST'"
            + " WHERE status = 'RUNNING' AND started_at < #{before}")
    int failLostRunning(@Param("before") LocalDateTime before, @Param("now") LocalDateTime now);

    @Delete("DELETE FROM job_run WHERE requested_at < #{before} AND status NOT IN ('PENDING','RUNNING') LIMIT 1000")
    int purge(@Param("before") LocalDateTime before);

    @Select("<script>SELECT * FROM job_run <where><if test='job != null'>job = #{job}</if></where>"
            + " ORDER BY requested_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<JobRunRow> page(@Param("job") String job, @Param("limit") int limit, @Param("offset") long offset);

    @Select("<script>SELECT COUNT(*) FROM job_run <where><if test='job != null'>job = #{job}</if></where></script>")
    long count(@Param("job") String job);
}
