package com.yuanyuan.config.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.config.api.ConfigError;
import com.yuanyuan.config.api.ExtDefinitionAdminApi.DefineCommand;
import com.yuanyuan.spi.ext.Capability;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 扩展定义的治理校验（专题“模型扩展与打标”§2、§4）：一期只开放 plat.*；能力只能声明拒绝。 */
public final class ExtDefinitionRules {

    private static final Pattern CODE = Pattern.compile("^plat(\\.[a-z][a-z0-9_]*)+$");
    private static final Set<String> KINDS = Set.of("TAG", "ATTRIBUTE");
    private static final Set<String> VALUE_TYPES = Set.of("BOOL", "ENUM", "STRING", "NUMBER", "JSON");
    private static final Set<String> TARGETS =
            Set.of("PRODUCT", "OFFER", "USER", "CART", "CART_ITEM", "PARENT_ORDER", "ORDER", "ORDER_ITEM");
    private static final Set<String> WRITERS = Set.of("OPS", "SELLER", "SYSTEM", "BUYER");
    private static final Set<String> CAPABILITIES =
            Arrays.stream(Capability.values()).map(Enum::name).collect(Collectors.toUnmodifiableSet());

    private ExtDefinitionRules() {}

    public static void validate(DefineCommand c) {
        if (c.code() == null
                || c.code().length() > 96
                || !CODE.matcher(c.code()).matches()) {
            throw invalid(MessageText.variant(ConfigError.CONFIG_EXT_INVALID, "code"));
        }
        if (!KINDS.contains(c.kind()) || !VALUE_TYPES.contains(c.valueType())) {
            throw invalid(MessageText.variant(ConfigError.CONFIG_EXT_INVALID, "type"));
        }
        if (c.targets() == null || c.targets().isEmpty() || !TARGETS.containsAll(c.targets())) {
            throw invalid(MessageText.variant(ConfigError.CONFIG_EXT_INVALID, "targets"));
        }
        if (c.writableBy() == null || c.writableBy().isEmpty() || !WRITERS.containsAll(c.writableBy())) {
            throw invalid(MessageText.variant(ConfigError.CONFIG_EXT_INVALID, "writableBy"));
        }
        if ("ENUM".equals(c.valueType())
                && (c.enumValues() == null || c.enumValues().isEmpty())) {
            throw invalid(MessageText.variant(ConfigError.CONFIG_EXT_INVALID, "enumValues"));
        }
        if (c.requiredOnPurchase()
                && (!"ATTRIBUTE".equals(c.kind()) || !c.writableBy().contains("BUYER"))) {
            throw invalid(MessageText.variant(ConfigError.CONFIG_EXT_INVALID, "required"));
        }
        validateCapabilities(c.capabilities());
        if (hasAudience(c)) {
            // 受众只对商品有意义；被引用的编码是否真是会员标由服务层查定义确认
            boolean goods = c.targets().contains("PRODUCT") || c.targets().contains("OFFER");
            if (!"TAG".equals(c.kind())
                    || !goods
                    || !CODE.matcher(c.audienceTag()).matches()) {
                throw invalid(MessageText.variant(ConfigError.CONFIG_EXT_INVALID, "audience"));
            }
        }
    }

    public static boolean hasAudience(DefineCommand c) {
        return c.audienceTag() != null && !c.audienceTag().isBlank();
    }

    /** 只接受已登记的能力，且值只能为 false（声明拒绝）。 */
    public static void validateCapabilities(Map<String, Boolean> capabilities) {
        if (capabilities == null) {
            return;
        }
        for (Map.Entry<String, Boolean> e : capabilities.entrySet()) {
            if (!CAPABILITIES.contains(e.getKey()) || !Boolean.FALSE.equals(e.getValue())) {
                throw invalid(MessageText.variant(ConfigError.CONFIG_EXT_INVALID, "capabilities"));
            }
        }
    }

    private static BizException invalid(MessageText text) {
        return new BizException(ConfigError.CONFIG_EXT_INVALID, text);
    }
}
