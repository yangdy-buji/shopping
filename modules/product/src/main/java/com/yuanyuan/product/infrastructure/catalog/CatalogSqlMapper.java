package com.yuanyuan.product.infrastructure.catalog;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 无单列主键的表（前台类目绑定、图文详情、幂等记录）用注解 SQL。 */
@Mapper
public interface CatalogSqlMapper {

    @Delete("DELETE FROM frontend_category_rel WHERE frontend_category_id = #{fcId}")
    int clearFrontendBindings(@Param("fcId") long frontendCategoryId);

    @Delete("DELETE FROM frontend_category_rel WHERE category_id = #{categoryId}")
    int clearCategoryBindings(@Param("categoryId") long categoryId);

    @Select("SELECT category_id FROM frontend_category_rel WHERE frontend_category_id = #{fcId}")
    List<Long> categoriesOfFrontend(@Param("fcId") long frontendCategoryId);

    @Insert("INSERT INTO frontend_category_rel (frontend_category_id, category_id) VALUES (#{fcId}, #{categoryId})")
    int bindFrontend(@Param("fcId") long frontendCategoryId, @Param("categoryId") long categoryId);

    @Select("SELECT frontend_category_id AS fc, category_id AS c FROM frontend_category_rel")
    List<java.util.Map<String, Object>> allFrontendBindings();

    @Select("SELECT frontend_category_id FROM frontend_category_rel WHERE category_id = #{categoryId}")
    List<Long> frontendCategoriesOf(@Param("categoryId") long categoryId);

    @Insert("""
            INSERT INTO product_detail (product_id, content, updated_at) VALUES (#{productId}, #{content}, #{now})
            ON DUPLICATE KEY UPDATE content = VALUES(content), updated_at = VALUES(updated_at)""")
    int upsertDetail(
            @Param("productId") long productId, @Param("content") String content, @Param("now") LocalDateTime now);

    @Select("SELECT content FROM product_detail WHERE product_id = #{productId}")
    String detailOf(@Param("productId") long productId);

    @Insert(
            "INSERT INTO product_request_log (request_id, operation, result_id, created_at) VALUES (#{requestId}, #{op}, #{resultId}, #{now})")
    int logRequest(
            @Param("requestId") String requestId,
            @Param("op") String operation,
            @Param("resultId") long resultId,
            @Param("now") LocalDateTime now);

    @Select("SELECT result_id FROM product_request_log WHERE request_id = #{requestId} AND operation = #{op}")
    Long requestResult(@Param("requestId") String requestId, @Param("op") String operation);
}
