package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatKnowledgeSource.Article;
import com.yuanyuan.chat.api.ChatKnowledgeSource.Item;
import com.yuanyuan.chat.api.ChatKnowledgeSource.Knowledge;
import com.yuanyuan.chat.domain.ChatReplyRules;
import com.yuanyuan.chat.domain.ChatReplyRules.Facts;
import com.yuanyuan.chat.domain.ChatReplyRules.Source;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * 一版公开知识在系统提示里的写法，与同一版内容的检查依据。只随内容变（不含时间与会话），提示词缓存才命得中。
 */
final class ChatCatalogPrompt {

    private final String version;
    private final String catalog;
    private final String kb;
    private final Map<String, Item> byRef = new HashMap<>();
    private final Map<String, Item> bySlug = new HashMap<>();
    private final Map<String, Source> itemSources = new HashMap<>();
    private final List<Source> articleSources = new ArrayList<>();
    private final Set<String> emails = new HashSet<>();

    ChatCatalogPrompt(Knowledge k) {
        this.version = k.version();
        StringBuilder items = new StringBuilder();
        for (Item i : k.items()) {
            byRef.put(i.refNo(), i);
            bySlug.put(i.slug(), i);
            StringBuilder one = new StringBuilder();
            new TreeMap<>(i.facts())
                    .forEach((key, v) -> one.append("- ")
                            .append(key)
                            .append(": ")
                            .append(line(v))
                            .append('\n'));
            items.append("## ")
                    .append(i.refNo())
                    .append(" | ")
                    .append(line(title(i)))
                    .append('\n')
                    .append(one)
                    .append('\n');
            itemSources.put(i.refNo(), Source.of(sourceText(i)));
        }
        StringBuilder articles = new StringBuilder();
        for (Article a : k.articles()) {
            String title = a.title().getOrDefault("en", "");
            articles.append("## ")
                    .append(a.code())
                    .append(" | ")
                    .append(line(title))
                    .append('\n')
                    .append(safe(a.body()))
                    .append("\n\n");
            articleSources.add(Source.of(title + "\n" + a.body()));
            emails.addAll(ChatReplyRules.emails(a.body()));
        }
        this.catalog = items.isEmpty() ? "(empty)" : items.toString().strip();
        this.kb = articles.isEmpty() ? "(empty)" : articles.toString().strip();
    }

    String version() {
        return version;
    }

    String catalog() {
        return catalog;
    }

    String kb() {
        return kb;
    }

    Optional<Item> byRef(String ref) {
        return Optional.ofNullable(byRef.get(ref));
    }

    Optional<Item> bySlug(String slug) {
        return slug == null ? Optional.empty() : Optional.ofNullable(bySlug.get(slug));
    }

    Facts facts(List<String> blockedTerms) {
        return new Facts(itemSources, articleSources, emails, blockedTerms);
    }

    /** 检查用的原文：字段名拆成词（leadTime → lead time），起订量数字带上单位，才认得出说的是什么。 */
    private static String sourceText(Item i) {
        StringBuilder sb = new StringBuilder(title(i)).append('\n');
        i.facts()
                .forEach((key, v) -> sb.append(
                                key.equals("moqQty")
                                        ? "moq " + v + " pcs"
                                        : key.replaceAll("(?<=[a-z])(?=[A-Z])", " ")
                                                        .toLowerCase(Locale.ROOT) + ": " + v)
                        .append('\n'));
        return sb.toString();
    }

    static String title(Item i) {
        String en = i.title().getOrDefault("en", "");
        return en.isBlank() ? i.title().getOrDefault("zh", "") : en;
    }

    private static String line(String v) {
        return safe(v).replaceAll("\\s+", " ").strip();
    }

    /** 公开内容由运营维护，同样不许带出分隔标签。 */
    private static String safe(String v) {
        return v == null ? "" : v.replace("<", "&lt;").replace(">", "&gt;");
    }
}
