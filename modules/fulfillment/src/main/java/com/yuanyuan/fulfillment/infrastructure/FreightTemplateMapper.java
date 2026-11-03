package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yuanyuan.common.model.DeliveryBy;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 运费模板与规则。修改用条件更新（WHERE version），影响 0 行即冲突。 */
@Mapper
public interface FreightTemplateMapper extends BaseMapper<FreightTemplateRow> {

    @Update("""
            UPDATE freight_template SET name = #{t.name}, charge_mode = #{t.chargeMode}, delivery_by = #{t.deliveryBy},
            is_default = #{t.isDefault}, operator_id = #{t.operatorId}, version = version + 1,
            updated_at = #{t.updatedAt} WHERE id = #{t.id} AND seller_id = #{t.sellerId} AND version = #{expected}
            AND status = 'ACTIVE'
            """)
    int updateGuarded(@Param("t") FreightTemplateRow t, @Param("expected") int expectedVersion);

    @Update("""
            UPDATE freight_template SET status = 'DISABLED', is_default = 0, operator_id = #{operatorId},
            version = version + 1, updated_at = #{now} WHERE id = #{id} AND version = #{version}
            """)
    int disable(
            @Param("id") long id,
            @Param("version") int version,
            @Param("operatorId") long operatorId,
            @Param("now") LocalDateTime now);

    /** 取消同一卖家、同一配送方的其他默认模板。 */
    @Update("""
            UPDATE freight_template SET is_default = 0, version = version + 1, updated_at = #{now}
            WHERE seller_id = #{sellerId} AND delivery_by = #{deliveryBy} AND is_default = 1 AND id <> #{exceptId}
            """)
    int clearOtherDefaults(
            @Param("sellerId") long sellerId,
            @Param("deliveryBy") DeliveryBy deliveryBy,
            @Param("exceptId") long exceptId,
            @Param("now") LocalDateTime now);

    @Select("""
            SELECT * FROM freight_template WHERE seller_id = #{sellerId} AND delivery_by = #{deliveryBy}
            AND is_default = 1 AND status = 'ACTIVE' ORDER BY id LIMIT 1
            """)
    FreightTemplateRow findDefault(@Param("sellerId") long sellerId, @Param("deliveryBy") DeliveryBy deliveryBy);

    @Delete("DELETE FROM freight_template_rule WHERE template_id = #{templateId}")
    int deleteRules(@Param("templateId") long templateId);
}
