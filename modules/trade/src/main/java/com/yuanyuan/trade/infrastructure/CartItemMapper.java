package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface CartItemMapper extends BaseMapper<CartItemRow> {

    /** 隐私删除（变更 iteration-5 #330）。 */
    @org.apache.ibatis.annotations.Delete("DELETE FROM cart_meta WHERE user_id = #{userId}")
    int deleteMeta(@org.apache.ibatis.annotations.Param("userId") long userId);
}
