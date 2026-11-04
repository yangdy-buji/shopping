package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface CredentialPoolMapper extends BaseMapper<CredentialPoolRow> {

    /** 分配：取可用凭证并加锁，跳过其他事务已锁住的行（并发下不重复分配）。 */
    @Select("""
            SELECT * FROM credential_pool WHERE offer_id = #{offerId} AND status = 'AVAILABLE'
            ORDER BY id LIMIT #{limit} FOR UPDATE SKIP LOCKED
            """)
    List<CredentialPoolRow> lockAvailable(@Param("offerId") long offerId, @Param("limit") int limit);

    @Update("""
            UPDATE credential_pool SET status = 'ALLOCATED', allocated_order_no = #{orderNo}, allocated_item_id = #{itemId},
            allocated_at = #{now} WHERE id = #{id} AND status = 'AVAILABLE'
            """)
    int allocate(
            @Param("id") long id,
            @Param("orderNo") String orderNo,
            @Param("itemId") long itemId,
            @Param("now") LocalDateTime now);

    /** 作废（未分配的人工作废；已分配的随退款撤销）。 */
    @Update("UPDATE credential_pool SET status = 'VOIDED', voided_at = #{now} WHERE id = #{id} AND status = #{from}")
    int voidFrom(@Param("id") long id, @Param("from") String from, @Param("now") LocalDateTime now);

    @Select("""
            <script>
            SELECT offer_id AS offerId, status, COUNT(*) AS cnt FROM credential_pool
            WHERE offer_id IN <foreach collection='offerIds' item='o' open='(' separator=',' close=')'>#{o}</foreach>
            GROUP BY offer_id, status
            </script>
            """)
    List<Map<String, Object>> countByOffer(@Param("offerIds") List<Long> offerIds);

    @Select("""
            SELECT offer_id AS offerId, status, COUNT(*) AS cnt FROM credential_pool WHERE seller_id = #{sellerId}
            GROUP BY offer_id, status
            """)
    List<Map<String, Object>> countBySeller(@Param("sellerId") long sellerId);

    @Select("SELECT COUNT(*) FROM credential_pool WHERE offer_id = #{offerId} AND status = 'AVAILABLE'")
    int available(@Param("offerId") long offerId);

    /** 低库存提醒去重：已登记且不是今天 → 改成今天（返回 1 表示本次应提醒）。 */
    @Update("""
            UPDATE credential_pool_alert SET alerted_on = #{day}, updated_at = #{now}
            WHERE offer_id = #{offerId} AND alerted_on <> #{day}
            """)
    int moveAlert(@Param("offerId") long offerId, @Param("day") LocalDate day, @Param("now") LocalDateTime now);

    /** 低库存提醒去重：首次登记（返回 1 表示本次应提醒；已存在返回 0）。 */
    @Insert("""
            INSERT IGNORE INTO credential_pool_alert (offer_id, alerted_on, updated_at) VALUES (#{offerId}, #{day}, #{now})
            """)
    int insertAlert(@Param("offerId") long offerId, @Param("day") LocalDate day, @Param("now") LocalDateTime now);
}
