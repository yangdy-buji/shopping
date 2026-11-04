package com.yuanyuan.payment.infrastructure;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/** 渠道路由规则（provider_route，迭代 5 切片 5E）。 */
@Mapper
public interface ProviderRouteMapper {

    /** 启用的规则，priority 升序（同优先级按 id）。 */
    @Select("SELECT id, provider, CAST(conditions AS CHAR) AS conditions, priority FROM provider_route"
            + " WHERE enabled = 1 ORDER BY priority, id")
    List<RouteRow> enabled();

    /** provider_route 一行（conditions 为 JSON 文本）。 */
    class RouteRow {
        public Long id;
        public String provider;
        public String conditions;
        public Integer priority;
    }
}
