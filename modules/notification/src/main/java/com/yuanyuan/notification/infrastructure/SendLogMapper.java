package com.yuanyuan.notification.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SendLogMapper extends BaseMapper<SendLogRow> {

    /** 频控：某时刻以来发给该收件人的某模板封数（已发或正在发；被拦截、失败的不占额度）。 */
    @Select("""
            SELECT COUNT(*) FROM notification_send_log
             WHERE recipient_type = #{type} AND recipient_id = #{id} AND template_code = #{template}
               AND created_at >= #{since} AND status IN ('PENDING', 'SENT', 'DELIVERED')""")
    int countSince(
            @Param("type") String recipientType,
            @Param("id") long recipientId,
            @Param("template") String templateCode,
            @Param("since") LocalDateTime since);
}
