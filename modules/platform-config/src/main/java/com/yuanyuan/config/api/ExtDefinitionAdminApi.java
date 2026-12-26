package com.yuanyuan.config.api;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 定义维护（调用方 web-admin；专题“模型扩展与打标”§8）。一期只有平台标 plat.*。审计由调用方与修改同一事务记录。
 * 带能力影响或受众的定义：启用人须不同于创建人；启用后改能力走 proposeCapabilities → approveCapabilities，复核人须不同于提交人。
 */
public interface ExtDefinitionAdminApi {

    /** 新建或修改草稿，返回 code。已启用的定义不能改。 */
    String define(DefineCommand cmd);

    void activate(String code, int expectedVersion, long operatorId);

    void deprecate(String code, int expectedVersion, long operatorId);

    /** DEPRECATED → RETIRED；调用方须先确认存量已清理。 */
    void retire(String code, int expectedVersion, long operatorId);

    void proposeCapabilities(String code, Map<String, Boolean> capabilities, int expectedVersion, long operatorId);

    void approveCapabilities(String code, int expectedVersion, long operatorId);

    void rejectCapabilities(String code, int expectedVersion, long operatorId);

    List<ExtDefinitionView> list(String target);

    ExtDefinitionView get(String code);

    record DefineCommand(
            String code,
            String kind,
            String valueType,
            List<ExtDefinitionView.EnumOption> enumValues,
            Set<String> targets,
            Set<String> writableBy,
            boolean buyerVisible,
            boolean sellerVisible,
            List<String> propagate,
            Map<String, Boolean> capabilities,
            boolean requiredOnPurchase,
            Integer maxLength,
            long operatorId,
            String audienceTag) {

        /** 不限受众。 */
        public DefineCommand(
                String code,
                String kind,
                String valueType,
                List<ExtDefinitionView.EnumOption> enumValues,
                Set<String> targets,
                Set<String> writableBy,
                boolean buyerVisible,
                boolean sellerVisible,
                List<String> propagate,
                Map<String, Boolean> capabilities,
                boolean requiredOnPurchase,
                Integer maxLength,
                long operatorId) {
            this(
                    code,
                    kind,
                    valueType,
                    enumValues,
                    targets,
                    writableBy,
                    buyerVisible,
                    sellerVisible,
                    propagate,
                    capabilities,
                    requiredOnPurchase,
                    maxLength,
                    operatorId,
                    null);
        }
    }
}
