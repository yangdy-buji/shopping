package com.yuanyuan.config.api;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import java.math.BigDecimal;
import tools.jackson.databind.json.JsonMapper;

/** 按定义校验实例值（打标、买家选择共用，专题“模型扩展与打标”§4 治理规则）。不合法抛 CONFIG_EXT_VALUE_INVALID。 */
public final class ExtValues {

    /** 单个值上限（entity_tag.value、order_tag.value）。 */
    public static final int MAX_VALUE = 512;

    /** 每个实体的标签与属性合计上限。 */
    public static final int MAX_PER_ENTITY = 32;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ExtValues() {}

    /** 规范化后的值：BOOL 标签为空串（也接受 true，存空串）。 */
    public static String normalize(ExtDefinitionView def, String raw) {
        String v = raw == null ? "" : raw.strip();
        if (v.length() > MAX_VALUE) {
            throw invalid(MessageText.variant(ConfigError.CONFIG_EXT_VALUE_INVALID, "tooLong"));
        }
        switch (def.valueType()) {
            case "BOOL" -> {
                if (!v.isEmpty() && !"true".equals(v)) {
                    throw invalid(MessageText.variant(ConfigError.CONFIG_EXT_VALUE_INVALID, "bool"));
                }
                return "";
            }
            case "ENUM" -> {
                if (def.enumValues() == null
                        || def.enumValues().stream().noneMatch(o -> o.value().equals(v))) {
                    throw invalid(MessageText.variant(ConfigError.CONFIG_EXT_VALUE_INVALID, "enumValue"));
                }
                return v;
            }
            case "NUMBER" -> {
                try {
                    new BigDecimal(v);
                } catch (NumberFormatException e) {
                    throw invalid(MessageText.variant(ConfigError.CONFIG_EXT_VALUE_INVALID, "number"));
                }
                return v;
            }
            case "JSON" -> {
                try {
                    JSON.readTree(v);
                } catch (RuntimeException e) {
                    throw invalid(MessageText.variant(ConfigError.CONFIG_EXT_VALUE_INVALID, "json"));
                }
                return v;
            }
            default -> {
                if (v.isEmpty()) {
                    throw invalid(MessageText.variant(ConfigError.CONFIG_EXT_VALUE_INVALID, "required"));
                }
                if (def.maxLength() != null && v.length() > def.maxLength()) {
                    throw invalid(MessageText.variant(ConfigError.CONFIG_EXT_VALUE_INVALID, "tooLong"));
                }
                return v;
            }
        }
    }

    private static BizException invalid(MessageText text) {
        return new BizException(ConfigError.CONFIG_EXT_VALUE_INVALID, text);
    }
}
