package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface GeoRegionMapper extends BaseMapper<GeoRegionRow> {

    /** 给定代码里有启用下级的那些（其余是叶子）。 */
    @Select("""
            <script>
            SELECT DISTINCT parent_code FROM geo_region
             WHERE enabled = 1 AND parent_code IN
             <foreach collection="codes" item="c" open="(" separator="," close=")">#{c}</foreach>
            </script>
            """)
    List<String> parentsWithChildren(@Param("codes") Collection<String> codes);
}
