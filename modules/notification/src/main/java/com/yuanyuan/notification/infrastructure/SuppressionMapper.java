package com.yuanyuan.notification.infrastructure;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SuppressionMapper {
    /** 收件地址是否在抑制名单中且对事务类消息也生效（硬退信、投诉为 ALL）。 */
    @Select(
            "SELECT COUNT(*) FROM suppression_list WHERE channel = #{channel} AND address_hash = #{hash} AND scope = 'ALL'")
    int countAllScope(@Param("channel") String channel, @Param("hash") String addressHash);

    /** 营销消息发送前：任意范围都拦截（退订 MARKETING、硬退信与投诉 ALL）。 */
    @Select("SELECT COUNT(*) FROM suppression_list WHERE channel = #{channel} AND address_hash = #{hash}")
    int countAnyScope(@Param("channel") String channel, @Param("hash") String addressHash);

    /** 退订写入范围 MARKETING；地址已有记录（可能是 ALL）时不动，不会把 ALL 降级。 */
    @Insert("""
            INSERT IGNORE INTO suppression_list (channel, address_hash, reason, scope, created_at)
            VALUES (#{channel}, #{hash}, 'UNSUBSCRIBE', 'MARKETING', #{now})""")
    int addUnsubscribe(
            @Param("channel") String channel, @Param("hash") String addressHash, @Param("now") LocalDateTime now);

    /** 重新同意：只清除退订记录，硬退信、投诉、STOP 不受影响。 */
    @Delete(
            "DELETE FROM suppression_list WHERE channel = #{channel} AND address_hash = #{hash} AND reason = 'UNSUBSCRIBE'")
    int removeUnsubscribe(@Param("channel") String channel, @Param("hash") String addressHash);

    /** 硬退信、投诉、STOP、人工：范围 ALL，覆盖已有的退订记录。 */
    @Insert("""
            INSERT INTO suppression_list (channel, address_hash, reason, scope, created_at)
            VALUES (#{channel}, #{hash}, #{reason}, 'ALL', #{now})
            ON DUPLICATE KEY UPDATE reason = VALUES(reason), scope = 'ALL'""")
    int addAllScope(
            @Param("channel") String channel,
            @Param("hash") String addressHash,
            @Param("reason") String reason,
            @Param("now") LocalDateTime now);
}
