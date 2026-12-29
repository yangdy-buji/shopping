package com.yuanyuan.merchant.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yuanyuan.common.model.CooperationMode;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 入驻申请，以及运营后台的第三方商家列表与开店（变更 iteration-5 #1065）。 */
@Mapper
public interface SellerApplicationMapper extends BaseMapper<SellerApplicationRow> {

    String SELLER_WHERE = " FROM seller s LEFT JOIN seller_application a ON a.pending_seller = s.id"
            + " WHERE s.type = 'THIRD_PARTY'"
            + "<if test='status != null'> AND s.status = #{status}</if>"
            + "<if test='pendingOnly'> AND a.id IS NOT NULL</if>"
            + "<if test='keyword != null'> AND (s.name LIKE CONCAT('%', #{keyword}, '%')"
            + " OR s.legal_name LIKE CONCAT('%', #{keyword}, '%')"
            + " OR s.id = #{keywordId})</if>";

    record SellerListRow(
            long id,
            String name,
            String legalName,
            CooperationMode cooperationMode,
            String status,
            Long pendingApplicationId,
            LocalDateTime createdAt) {}

    @Select("<script>SELECT s.id, s.name, s.legal_name, s.cooperation_mode, s.status, a.id AS pending_application_id,"
            + " s.created_at" + SELLER_WHERE
            + " ORDER BY (a.id IS NULL), s.id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<SellerListRow> sellers(
            @Param("status") String status,
            @Param("keyword") String keyword,
            @Param("keywordId") long keywordId,
            @Param("pendingOnly") boolean pendingOnly,
            @Param("size") int size,
            @Param("offset") long offset);

    @Select("<script>SELECT COUNT(*)" + SELLER_WHERE + "</script>")
    long countSellers(
            @Param("status") String status,
            @Param("keyword") String keyword,
            @Param("keywordId") long keywordId,
            @Param("pendingOnly") boolean pendingOnly);

    @Insert("INSERT INTO shop (id, seller_id, name, status, return_address, aftersale_config, created_at, updated_at)"
            + " VALUES (#{id}, #{sellerId}, #{name}, 'OPEN', #{returnAddress}, #{aftersaleConfig}, #{now}, #{now})")
    int insertShop(
            @Param("id") long id,
            @Param("sellerId") long sellerId,
            @Param("name") String name,
            @Param("returnAddress") String returnAddress,
            @Param("aftersaleConfig") String aftersaleConfig,
            @Param("now") LocalDateTime now);

    @Update("UPDATE shop SET name = #{name}, return_address = #{returnAddress}, updated_at = #{now},"
            + " version = version + 1 WHERE seller_id = #{sellerId}")
    int updateShop(
            @Param("sellerId") long sellerId,
            @Param("name") String name,
            @Param("returnAddress") String returnAddress,
            @Param("now") LocalDateTime now);
}
