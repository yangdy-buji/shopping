package com.yuanyuan.spi.ext;

import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.BizIdentity;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 匹配表达式（专题 §9.2）：{@code &&} 连接的条件，全部成立才命中。
 *
 * <ul>
 *   <li>{@code *}：总是命中（默认实现）
 *   <li>{@code tag:plat.oversize}：实体级或任一行有这个标签
 *   <li>{@code attr:plat.packing_slip=GIFT}、{@code attr:plat.gift_order}：实体级或任一行的属性等于该值 / 有这个属性
 *   <li>{@code seller:1024}
 *   <li>{@code fulfillment:VOUCHER}、{@code fulfillment:VOUCHER,CREDENTIAL}：履约类型是其一
 *   <li>{@code denied:CARTABLE}：任一行被拒绝这个能力（能力可能由任意定义带来，所以不按标签 code 判定）
 *   <li>{@code biz:self.vsmall.2c}：请求的业务身份是它或它的子身份（平台 SPI 计划 R3）
 * </ul>
 * 判定读 {@link BizContext} 的场景与属性（由 {@link ExtFacts} 组装，口径同原 {@code TagContext}）。
 */
public final class ExtensionMatch {

    /** 一个条件。 */
    private sealed interface Term {
        boolean test(BizContext ctx);
    }

    private record Always() implements Term {
        @Override
        public boolean test(BizContext ctx) {
            return true;
        }
    }

    private record TagTerm(String code) implements Term {
        @Override
        public boolean test(BizContext ctx) {
            return ctx.hasScene(ExtFacts.TAG + code);
        }
    }

    private record AttrTerm(String code, String value) implements Term {
        @Override
        public boolean test(BizContext ctx) {
            return value == null ? ctx.hasAttribute(code) : ctx.hasAttribute(code, value);
        }
    }

    private record SellerTerm(long sellerId) implements Term {
        @Override
        public boolean test(BizContext ctx) {
            return ctx.hasScene(ExtFacts.SELLER + sellerId);
        }
    }

    private record FulfillmentTerm(Set<String> types) implements Term {
        @Override
        public boolean test(BizContext ctx) {
            return types.stream().anyMatch(t -> ctx.hasScene(ExtFacts.FULFILLMENT + t));
        }
    }

    private record DeniedTerm(Capability capability) implements Term {
        @Override
        public boolean test(BizContext ctx) {
            return ctx.hasScene(ExtFacts.DENIED + capability.name());
        }
    }

    private record BizTerm(BizIdentity identity) implements Term {
        @Override
        public boolean test(BizContext ctx) {
            return ctx.identity().isSameOrDescendantOf(identity);
        }
    }

    private final String expression;
    private final List<Term> terms;

    private ExtensionMatch(String expression, List<Term> terms) {
        this.expression = expression;
        this.terms = terms;
    }

    /** @throws IllegalArgumentException 表达式不合法（启动校验） */
    public static ExtensionMatch parse(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new IllegalArgumentException("empty extension match");
        }
        List<Term> terms = new ArrayList<>();
        for (String raw : expression.split("&&")) {
            terms.add(term(raw.strip(), expression));
        }
        return new ExtensionMatch(expression, List.copyOf(terms));
    }

    private static Term term(String t, String expression) {
        if ("*".equals(t)) {
            return new Always();
        }
        int colon = t.indexOf(':');
        String kind = colon < 0 ? "" : t.substring(0, colon);
        String value = colon < 0 ? "" : t.substring(colon + 1).strip();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("bad extension match: " + expression);
        }
        try {
            return switch (kind) {
                case "tag" -> new TagTerm(value);
                case "attr" -> {
                    int eq = value.indexOf('=');
                    yield eq < 0
                            ? new AttrTerm(value, null)
                            : new AttrTerm(value.substring(0, eq), value.substring(eq + 1));
                }
                case "seller" -> new SellerTerm(Long.parseLong(value));
                case "fulfillment" -> new FulfillmentTerm(Set.of(value.split("\\s*,\\s*")));
                case "denied" -> new DeniedTerm(Capability.valueOf(value));
                case "biz" -> new BizTerm(BizIdentity.of(value));
                default -> throw new IllegalArgumentException("unknown term");
            };
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("bad extension match: " + expression, e);
        }
    }

    public boolean matches(BizContext ctx) {
        return terms.stream().allMatch(t -> t.test(ctx));
    }

    /** 带 seller 条件的是商家相关实现：同优先级排在平台实现之后。 */
    public boolean sellerScoped() {
        return terms.stream().anyMatch(SellerTerm.class::isInstance);
    }

    /** 只有 {@code *}：默认实现。 */
    public boolean isDefault() {
        return terms.size() == 1 && terms.getFirst() instanceof Always;
    }

    /** 引用的定义 code（tag: 与 attr:），守护测试核对都已登记。 */
    public List<String> referencedCodes() {
        List<String> out = new ArrayList<>();
        for (Term t : terms) {
            if (t instanceof TagTerm tag) {
                out.add(tag.code());
            } else if (t instanceof AttrTerm attr) {
                out.add(attr.code());
            }
        }
        return out;
    }

    @Override
    public String toString() {
        return expression;
    }
}
