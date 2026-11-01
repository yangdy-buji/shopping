package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.util.List;

/**
 * 商家工作台履约配置（履约“服务接口（Java）”SellerFulfillmentApi；由 web-admin 调用并传入 sellerId，一期自营 seller_id = 1）。
 * 迭代 2 只提供运费模板（管理后台“运费模板”页）；发货中心、商家配送、服务券核销、凭证池、发货规则与包材等方法随迭代 3 加入本接口。
 * listing（发品助手）只读调用 listFreightTemplates。
 */
public interface SellerFulfillmentApi {

    /** 新建（id 为空）或修改；isDefault = true 时取消同卖家其他默认模板；修改按 expectedVersion 条件更新。返回模板 id。 */
    long saveFreightTemplate(FreightTemplateDto template);

    List<FreightTemplateDto> listFreightTemplates(long sellerId);

    /** 停用（status = DISABLED）；仍被 offer 引用的模板也可停用，计价改用卖家默认模板（设计未定义，变更 #15）。 */
    void disableFreightTemplate(long sellerId, long templateId, long operatorId);

    /**
     * @param regionType ALL / STATE
     * @param regionCodes STATE 时的州代码，如 ["AK","HI"]
     * @param undeliverable true = 不配送该区域
     * @param firstUnit 首重（oz）或首件，按模板 chargeMode
     */
    record FreightRuleDto(
            String serviceLevel,
            String regionType,
            List<String> regionCodes,
            boolean undeliverable,
            BigDecimal firstUnit,
            Money firstFee,
            BigDecimal additionalUnit,
            Money additionalFee,
            int priority) {}

    /**
     * @param chargeMode FIXED / BY_WEIGHT / BY_QUANTITY
     * @param status ACTIVE / DISABLED（保存时忽略）
     * @param version 修改时为 expectedVersion
     * @param deliveryBy PLATFORM（平台配送运费模板）/ SELLER（商家配送运费模板）；为空按 PLATFORM（切片 1 追加，变更 #15 决定）
     */
    record FreightTemplateDto(
            Long id,
            long sellerId,
            String name,
            String chargeMode,
            boolean isDefault,
            List<FreightRuleDto> rules,
            String status,
            Integer version,
            Long operatorId,
            String deliveryBy) {

        /** 追加 deliveryBy 前的构造器（保持源码兼容），配送方按 PLATFORM。 */
        public FreightTemplateDto(
                Long id,
                long sellerId,
                String name,
                String chargeMode,
                boolean isDefault,
                List<FreightRuleDto> rules,
                String status,
                Integer version,
                Long operatorId) {
            this(id, sellerId, name, chargeMode, isDefault, rules, status, version, operatorId, "PLATFORM");
        }
    }
}
