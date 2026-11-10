package com.yuanyuan.search.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface CmsPageVersionMapper extends BaseMapper<CmsPageVersionRow> {

    /** 条件更新：多实例只有一个通告。 */
    @Update(
            "UPDATE cms_page_version SET effective_announced_at = #{now} WHERE id = #{id} AND effective_announced_at IS NULL")
    int markAnnounced(@Param("id") long id, @Param("now") LocalDateTime now);
}
