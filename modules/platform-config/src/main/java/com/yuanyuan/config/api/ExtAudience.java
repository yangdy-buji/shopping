package com.yuanyuan.config.api;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 受众判定（专题“模型扩展与打标”，变更 iteration-5 #1056）：商品标签的定义可以限定“只有带某个会员标的用户能看能买”。
 * 详情、购物车、结算、提交与买家资产都用这一个判定，不在各处另写。
 *
 * <p>判不准时按不开放处理：没有登录用户、读不到定义时，带 {@link #TEST} 的商品仍然受限。
 */
public final class ExtAudience {

    /** 测试标：打在商品、会员与订单上是同一个编码。 */
    public static final String TEST = "plat.test";

    private ExtAudience() {}

    /** 看和买带有这些标签的商品需要的会员标；空集表示谁都可以。 */
    public static Set<String> required(Map<String, ExtDefinitionView> defs, Collection<String> goodsTags) {
        if (goodsTags == null || goodsTags.isEmpty()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String code : goodsTags) {
            ExtDefinitionView d = defs == null ? null : defs.get(code);
            if (d != null && d.effective() && d.audienceTag() != null) {
                out.add(d.audienceTag());
            } else if (TEST.equals(code)) {
                out.add(TEST);
            }
        }
        return out;
    }

    /** @param viewerTags 当前用户的会员标（UserTagApi.activeCodes），未登录为空集 */
    public static boolean allowed(
            Map<String, ExtDefinitionView> defs, Collection<String> goodsTags, Set<String> viewerTags) {
        Set<String> required = required(defs, goodsTags);
        return required.isEmpty() || (viewerTags != null && viewerTags.containsAll(required));
    }

    public static boolean isTest(Map<String, ?> tags) {
        return tags != null && tags.containsKey(TEST);
    }
}
