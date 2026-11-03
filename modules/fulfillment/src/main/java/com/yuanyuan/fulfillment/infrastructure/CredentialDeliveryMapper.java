package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface CredentialDeliveryMapper extends BaseMapper<CredentialDeliveryRow> {

    /** 首次查看：只在 SENT 时置 VIEWED 并记 first_viewed_at（返回 1 表示本次是首次）。 */
    @Update("""
            UPDATE credential_delivery SET status = 'VIEWED', first_viewed_at = #{now}, view_count = view_count + 1,
            version = version + 1, updated_at = #{now} WHERE id = #{id} AND status = 'SENT'
            """)
    int markFirstView(@Param("id") long id, @Param("now") LocalDateTime now);

    @Update("""
            UPDATE credential_delivery SET view_count = view_count + 1, updated_at = #{now}
            WHERE id = #{id} AND status = 'VIEWED'
            """)
    int countView(@Param("id") long id, @Param("now") LocalDateTime now);
}
