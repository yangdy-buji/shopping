package com.yuanyuan.b2b.domain;

import com.yuanyuan.b2b.api.Bilingual;

/** 展示类目能不能上站：名称、简介、封面替代文本双语，封面 key 有效（站点快照契约要求每个类目有封面）。不完整的类目可以保存，但不能承载已发布的内容。 */
public final class CategoryRules {

    private CategoryRules() {}

    public static boolean complete(Bilingual name, Bilingual intro, String coverKey, Bilingual coverAlt) {
        return complete(name) && complete(intro) && MediaKeys.valid(coverKey) && complete(coverAlt);
    }

    private static boolean complete(Bilingual b) {
        return b != null && b.complete();
    }
}
