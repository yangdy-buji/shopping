package com.yuanyuan.payment.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 渠道客户与已保存的支付方式（切片 P A28）。 */
@Mapper
public interface SavedMethodMapper {

    /** 付款方在渠道的客户。 */
    class CustomerRow {
        public Long id;
        public String payerType;
        public Long userId;
        public String provider;
        /** 收款连接（平台 SPI 计划 M5，副本；路由以 channel-payment 的绑定为准）。 */
        public String connectionId;

        public String channelCustomerId;
        public LocalDateTime createdAt;
        /** 隐私删除去标识的时间（user_id 改为 -id，#399）；为空 = 正常。 */
        public LocalDateTime erasedAt;
    }

    /** 已保存的支付方式。fingerprint 为支付方式身份哈希（不存渠道原始指纹）。 */
    class SavedRow {
        public Long id;
        public String payerType;
        public Long userId;
        public String provider;
        /** 收款连接（平台 SPI 计划 M5，副本；路由以 channel-payment 的绑定为准）。 */
        public String connectionId;

        public String channelCustomerId;
        public String channelPmId;
        public String method;
        public String brand;
        public String last4;
        public Integer expMonth;
        public Integer expYear;
        public String fingerprint;
        public String usageScope;
        public Boolean isDefault;
        public Integer subscriptionInUse;
        public String status;
        public String sourceTxnNo;
        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;
        public Integer version;
    }

    @Select(
            "SELECT * FROM pay_customer WHERE payer_type = #{payerType} AND user_id = #{userId} AND provider = #{provider}")
    CustomerRow findCustomer(
            @Param("payerType") String payerType, @Param("userId") long userId, @Param("provider") String provider);

    @Insert("""
            INSERT IGNORE INTO pay_customer (id, payer_type, user_id, provider, connection_id, channel_customer_id, created_at)
            VALUES (#{c.id}, #{c.payerType}, #{c.userId}, #{c.provider}, IFNULL(#{c.connectionId}, ''), #{c.channelCustomerId},
              #{c.createdAt})
            """)
    int insertCustomerIgnore(@Param("c") CustomerRow row);

    @Select("""
            SELECT * FROM saved_payment_method WHERE payer_type = #{payerType} AND user_id = #{userId} AND status = 'ACTIVE'
            ORDER BY is_default DESC, created_at DESC, id DESC
            """)
    List<SavedRow> active(@Param("payerType") String payerType, @Param("userId") long userId);

    @Select("SELECT * FROM saved_payment_method WHERE id = #{id}")
    SavedRow find(@Param("id") long id);

    @Select("SELECT * FROM saved_payment_method WHERE provider = #{provider} AND channel_pm_id = #{pmId}")
    SavedRow findByChannelPm(@Param("provider") String provider, @Param("pmId") String channelPmId);

    @Insert("""
            INSERT IGNORE INTO saved_payment_method (id, payer_type, user_id, provider, connection_id, channel_customer_id, channel_pm_id, method,
              brand, last4, exp_month, exp_year, fingerprint, usage_scope, is_default, subscription_in_use, status, source_txn_no,
              created_at, updated_at, version) VALUES (#{r.id}, #{r.payerType}, #{r.userId}, #{r.provider}, IFNULL(#{r.connectionId}, ''), #{r.channelCustomerId},
              #{r.channelPmId}, #{r.method}, #{r.brand}, #{r.last4}, #{r.expMonth}, #{r.expYear}, #{r.fingerprint}, #{r.usageScope},
              #{r.isDefault}, 0, 'ACTIVE', #{r.sourceTxnNo}, #{r.createdAt}, #{r.createdAt}, 0)
            """)
    int insertIgnore(@Param("r") SavedRow row);

    @Update("""
            UPDATE saved_payment_method SET is_default = 0, updated_at = #{now}
            WHERE payer_type = #{payerType} AND user_id = #{userId} AND is_default = 1 AND id <> #{keepId}
            """)
    int clearDefault(
            @Param("payerType") String payerType,
            @Param("userId") long userId,
            @Param("keepId") long keepId,
            @Param("now") LocalDateTime now);

    @Update("""
            UPDATE saved_payment_method SET is_default = 1, updated_at = #{now}, version = version + 1
            WHERE id = #{id} AND status = 'ACTIVE'
            """)
    int markDefault(@Param("id") long id, @Param("now") LocalDateTime now);

    // ---- 隐私删除（一期收尾切片 F，变更 iteration-4 #398、#399） ----

    /** 付款方的全部已保存支付方式（含已解除、已过期）。 */
    @Select("SELECT * FROM saved_payment_method WHERE payer_type = #{payerType} AND user_id = #{userId} ORDER BY id")
    List<SavedRow> allOf(@Param("payerType") String payerType, @Param("userId") long userId);

    /** 渠道侧已解除后删除本地记录（品牌、尾号、有效期与支付方式身份哈希一并删除）。 */
    @Delete("DELETE FROM saved_payment_method WHERE id = #{id}")
    int deleteSaved(@Param("id") long id);

    /** 付款方在各渠道的客户（未去标识的）。 */
    @Select("SELECT * FROM pay_customer WHERE payer_type = #{payerType} AND user_id = #{userId} AND user_id > 0")
    List<CustomerRow> customersOf(@Param("payerType") String payerType, @Param("userId") long userId);

    /**
     * 去标识：user_id 改为 -id（唯一键 (payer_type, user_id, provider) 下多个已删除客户互不冲突），断开与账号的关联；
     * 渠道 Customer ID 保留（pay_transaction 中的法定交易记录仍引用它，渠道侧删除 Customer 随 E7）。
     */
    @Update("UPDATE pay_customer SET user_id = -id, erased_at = #{now} WHERE id = #{id} AND user_id > 0")
    int eraseCustomer(@Param("id") long id, @Param("now") LocalDateTime now);

    /** 删除或被同一张新卡替换：ACTIVE → DETACHED（不再出现在列表、不能再使用）。 */
    @Update("""
            UPDATE saved_payment_method SET status = 'DETACHED', is_default = 0, updated_at = #{now}, version = version + 1
            WHERE id = #{id} AND status = 'ACTIVE'
            """)
    int detach(@Param("id") long id, @Param("now") LocalDateTime now);
}
