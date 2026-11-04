package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface WorkOrderProofMapper extends BaseMapper<WorkOrderProofRow> {

    /** 工单终结满留存期的凭证（序列号不含个人信息，不在内）；按 id 翻页。 */
    @Select("""
            SELECT p.* FROM work_order_proof p
              JOIN service_work_order w ON w.work_order_no = p.work_order_no
             WHERE p.id > #{afterId}
               AND p.proof_type <> 'SERIAL_NO'
               AND w.status IN ('COMPLETED', 'FAILED', 'CANCELLED')
               AND COALESCE(w.completed_at, w.updated_at) <= #{cutoff}
             ORDER BY p.id
             LIMIT #{limit}""")
    List<WorkOrderProofRow> expired(
            @Param("cutoff") LocalDateTime cutoff, @Param("afterId") long afterId, @Param("limit") int limit);
}
