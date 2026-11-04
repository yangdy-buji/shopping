package com.yuanyuan.search.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface CmsPageMapper extends BaseMapper<CmsPageRow> {

    /** 帮助中心目录一行：页面 + 生效版本的标题。 */
    class HelpRow {
        public String slug;
        public String title;
        public String category;
        public LocalDateTime effectiveAt;
    }

    /** 条件更新：每次写操作递增版本；0 行 = 并发冲突。 */
    @Update("UPDATE cms_page SET version = version + 1, title = #{title}, category = #{category},"
            + " sort_order = #{sortOrder}, status = #{status}, updated_at = #{now}"
            + " WHERE id = #{id} AND version = #{expected}")
    int updateIfVersion(
            @Param("id") long id,
            @Param("title") String title,
            @Param("category") String category,
            @Param("sortOrder") int sortOrder,
            @Param("status") String status,
            @Param("expected") int expectedVersion,
            @Param("now") LocalDateTime now);

    /** 同一模块内两张表：每页取生效版本（PUBLISHED 且 effective_at 已到的版本号最大的一版：先排了定时、又立即发了新版时，定时的旧版到点不会盖掉新版）。 */
    @Select("SELECT p.slug, v.title, p.category, v.effective_at FROM cms_page p"
            + " JOIN cms_page_version v ON v.id = (SELECT v2.id FROM cms_page_version v2"
            + "   WHERE v2.page_id = p.id AND v2.status = 'PUBLISHED' AND v2.effective_at <= #{now}"
            + "   ORDER BY v2.version_no DESC LIMIT 1)"
            + " WHERE p.type = 'HELP' AND p.status = 'PUBLISHED'"
            + " ORDER BY p.category, p.sort_order, p.id")
    List<HelpRow> listLiveHelp(@Param("now") LocalDateTime now);
}
