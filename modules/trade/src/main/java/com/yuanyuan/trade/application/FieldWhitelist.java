package com.yuanyuan.trade.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.trade.infrastructure.FieldWhitelistMapper;
import com.yuanyuan.trade.infrastructure.FieldWhitelistRow;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * SET_FIELD 路径白名单（checkout_field_whitelist；专题“结算页与购物车组件化协议”§4.4）：路径须匹配启用的模式
 * （{groupKey} / {sellerId} 占位），按值类型、长度与正则校验。购物车用 cartAttrs / sellerAttrs 前缀，结算页用 orderAttrs / groupAttrs 前缀。
 */
@Component
public class FieldWhitelist {

    private final FieldWhitelistMapper mapper;

    FieldWhitelist(FieldWhitelistMapper mapper) {
        this.mapper = mapper;
    }

    /** 校验通过返回空；否则返回原因（面向买家的英文）。空串值表示清除，只校验路径。 */
    public Optional<String> validate(String path, String value) {
        if (path == null || path.isBlank()) {
            return Optional.of("Field path is required.");
        }
        for (FieldWhitelistRow r : mapper.selectList(new QueryWrapper<FieldWhitelistRow>().eq("enabled", 1))) {
            if (!toRegex(r.pathPattern).matcher(path).matches()) {
                continue;
            }
            if (value == null || value.isEmpty()) {
                return Optional.empty();
            }
            if (value.length() > (r.maxLength == null ? 255 : r.maxLength)) {
                return Optional.of("This field is too long.");
            }
            if ("BOOL".equals(r.valueType) && !("true".equals(value) || "false".equals(value))) {
                return Optional.of("This field must be true or false.");
            }
            if (r.valueRegex != null
                    && !r.valueRegex.isBlank()
                    && !Pattern.compile(r.valueRegex).matcher(value).matches()) {
                return Optional.of("This value isn't allowed.");
            }
            return Optional.empty();
        }
        return Optional.of("This field can't be changed.");
    }

    static Pattern toRegex(String pattern) {
        StringBuilder sb = new StringBuilder("^");
        for (String part : pattern.split("\\.", -1)) {
            if (sb.length() > 1) {
                sb.append("\\.");
            }
            sb.append(part.startsWith("{") && part.endsWith("}") ? "[A-Za-z0-9_-]+" : Pattern.quote(part));
        }
        return Pattern.compile(sb.append('$').toString());
    }
}
