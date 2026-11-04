package com.yuanyuan.product.infrastructure.listing;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ListingSkillReleaseMapper extends BaseMapper<ListingSkillReleaseRow> {

    @Update("UPDATE listing_skill_release SET download_count = download_count + 1 WHERE id = #{id}")
    int incrementDownloads(@Param("id") long id);
}
