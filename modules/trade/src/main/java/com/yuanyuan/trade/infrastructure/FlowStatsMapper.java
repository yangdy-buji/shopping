package com.yuanyuan.trade.infrastructure;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/** 交易流程查看的在途统计（变更 iteration-5 #252）。 */
@Mapper
public interface FlowStatsMapper {

    class FlowCount {
        public String orderFlowType;
        public String status;
        public long orders;
    }

    /** 只统计未到终态的子单；status 在 idx_auto_complete、idx_user_status 之外无单列索引，后台低频页面可接受。 */
    @Select("SELECT order_flow_type, status, COUNT(*) AS orders FROM trade_order"
            + " WHERE status IN ('WAIT_PAY', 'WAIT_SHIP', 'SHIPPED') GROUP BY order_flow_type, status")
    List<FlowCount> countInFlight();
}
