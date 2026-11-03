package com.yuanyuan.aftersale.infrastructure;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 退回发件人改地址重发的新地址密文（aftersale_order.reship_ship_to，变更 iteration-4 #382）。 */
@Mapper
public interface RedeliveryMapper {

    @Update("UPDATE aftersale_order SET reship_ship_to = #{cipher}, updated_at = #{now} WHERE aftersale_no = #{no}")
    int save(@Param("no") String aftersaleNo, @Param("cipher") byte[] cipher, @Param("now") LocalDateTime now);

    /** 单列 byte[] 不能直接作结果类型（MyBatis 按数组元素映射），用行对象承接。 */
    @Select("SELECT reship_ship_to FROM aftersale_order WHERE aftersale_no = #{no}")
    CipherRow load(@Param("no") String aftersaleNo);

    /** 密文行。 */
    class CipherRow {
        public byte[] reshipShipTo;
    }
}
