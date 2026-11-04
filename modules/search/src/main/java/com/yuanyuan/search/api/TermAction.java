package com.yuanyuan.search.api;

/** 搜索词干预动作（搜索与导购“领域模型”）。 */
public enum TermAction {
    /** 置顶：payload {productIds}，只在综合排序生效。 */
    PIN,
    /** 提权：payload {field,value,factor}（factor &gt; 1），只在综合排序生效。 */
    BOOST,
    /** 降权：payload {field,value,factor}（0 &lt; factor &lt; 1），只在综合排序生效。 */
    BURY,
    /** 跳转：payload {url}，只允许站内路径。 */
    REDIRECT,
    /** 屏蔽：payload {productIds} 对该词隐藏这些商品（按款）；空 payload 屏蔽整个词（零结果，不进联想与热搜）。 */
    BLOCK
}
