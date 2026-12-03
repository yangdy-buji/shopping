package com.yuanyuan.payment.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 渠道路由规则（provider_route，迭代 5 切片 5E）。 */
@Mapper
public interface ProviderRouteMapper {

    /** 启用的规则，priority 升序（同优先级按 id）。 */
    @Select("SELECT id, provider, CAST(conditions AS CHAR) AS conditions, priority FROM provider_route"
            + " WHERE enabled = 1 ORDER BY priority, id")
    List<RouteRow> enabled();

    /** 全部规则（含停用），站点初始化对齐币种用（中国站 cn-#29）。 */
    @Select("SELECT id, provider, CAST(conditions AS CHAR) AS conditions, enabled FROM provider_route ORDER BY id")
    List<RouteState> all();

    @Update("UPDATE provider_route SET enabled = #{enabled}, updated_by = 0, updated_at = #{now} WHERE id = #{id}")
    int setEnabled(@Param("id") long id, @Param("enabled") int enabled, @Param("now") LocalDateTime now);

    /** 规则与启停状态。 */
    class RouteState {
        public Long id;
        public String provider;
        public String conditions;
        public Integer enabled;
    }

    /** provider_route 一行（conditions 为 JSON 文本）。 */
    class RouteRow {
        public Long id;
        public String provider;
        public String conditions;
        public Integer priority;
    }
}
