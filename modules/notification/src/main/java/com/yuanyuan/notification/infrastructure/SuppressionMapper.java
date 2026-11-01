package com.yuanyuan.notification.infrastructure;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SuppressionMapper {
    /** 收件地址是否在抑制名单中且对事务类消息也生效（硬退信、投诉为 ALL）。 */
    @Select(
            "SELECT COUNT(*) FROM suppression_list WHERE channel = #{channel} AND address_hash = #{hash} AND scope = 'ALL'")
    int countAllScope(@Param("channel") String channel, @Param("hash") String addressHash);
}
