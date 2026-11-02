package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AddressChangeMapper extends BaseMapper<AddressChangeRow> {

    /** 差额退款进度；SUCCEEDED 为终态不再改。 */
    @Update("UPDATE order_address_change SET refund_no = COALESCE(#{refundNo}, refund_no), refund_status = #{status},"
            + " updated_at = #{now} WHERE change_no = #{changeNo} AND refund_status <> 'SUCCEEDED'")
    int markRefund(
            @Param("changeNo") String changeNo,
            @Param("refundNo") String refundNo,
            @Param("status") String status,
            @Param("now") LocalDateTime now);
}
