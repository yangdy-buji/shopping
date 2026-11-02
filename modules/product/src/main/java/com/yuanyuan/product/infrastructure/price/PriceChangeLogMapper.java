package com.yuanyuan.product.infrastructure.price;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PriceChangeLogMapper extends BaseMapper<PriceChangeLogRow> {

    /** 各 offer 的当前价格版本（列 offer_id、v）；没有日志的 offer 不在结果中。 */
    @Select("""
            <script>SELECT offer_id, MAX(price_version) AS v FROM price_change_log WHERE offer_id IN
            <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            GROUP BY offer_id</script>""")
    List<Map<String, Object>> maxVersions(@Param("ids") Collection<Long> offerIds);
}
