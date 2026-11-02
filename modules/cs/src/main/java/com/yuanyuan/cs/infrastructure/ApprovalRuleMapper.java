package com.yuanyuan.cs.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ApprovalRuleMapper extends BaseMapper<ApprovalRuleRow> {

    @Select(
            "SELECT * FROM compensation_approval_rule WHERE `type` = #{type} AND bearer = #{bearer} AND status = 'ACTIVE'"
                    + " ORDER BY max_amount")
    List<ApprovalRuleRow> active(@Param("type") String type, @Param("bearer") String bearer);

    @Select("SELECT * FROM compensation_approval_rule WHERE status = 'ACTIVE' ORDER BY `type`, bearer, max_amount")
    List<ApprovalRuleRow> allActive();

    @Update("UPDATE compensation_approval_rule SET status = 'DISABLED', updated_by = #{op}, updated_at = #{now}"
            + " WHERE `type` = #{type} AND status = 'ACTIVE'")
    int disableType(@Param("type") String type, @Param("op") long operatorId, @Param("now") LocalDateTime now);
}
