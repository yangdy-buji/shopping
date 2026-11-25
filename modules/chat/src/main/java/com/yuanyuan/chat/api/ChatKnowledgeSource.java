package com.yuanyuan.chat.api;

import java.util.List;
import java.util.Map;

/** AI 接待的知识来源（端口，b2b 在步 4 实现）：已发布目录与知识库，不含价格、库存与货源。 */
public interface ChatKnowledgeSource {

    Knowledge load();

    /** @param version 内容哈希；相同即内容没变（提示词缓存用） */
    record Knowledge(String version, List<Item> items, List<Article> articles) {}

    /**
     * 已发布商品。
     *
     * @param title 双语标题 {en, zh}
     * @param facts 英文精简字段（规格、起订量、定制说明等），按键名排序
     */
    record Item(String refNo, String slug, Map<String, String> title, Map<String, String> facts) {}

    /** @param title 双语标题；@param body 英文正文 */
    record Article(String code, String category, Map<String, String> title, String body) {}
}
