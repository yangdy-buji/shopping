package com.yuanyuan.growth.domain;

import com.yuanyuan.growth.api.Platform;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 各平台的发布限制（G3 前的静态表，引流页「各平台发布能力与限制」；G3 起以接入包的 PlatformProfile 为准）。
 *
 * <p>字数按「正文 + 空格 + 话题标签（# 加标签，空格分隔）」计；正文链接可点的平台（Pinterest 链接走 Pin 的链接字段，不计入）中，
 * Facebook 与 X 把链接放在正文末尾：X 的链接按 23 个字符计（t.co），Facebook 按实际长度。
 */
public final class PlatformRules {

    /** X 的链接一律按 23 个字符计。 */
    public static final int X_LINK_LENGTH = 23;

    /**
     * @param maxTextLength 正文 + 话题标签（+ 正文里的链接）的最大字符数
     * @param maxHashtags 话题标签个数上限
     * @param minMedia 至少几张图（Pinterest、Instagram、TikTok 图文必须有图）
     * @param maxMedia 至多几张图
     * @param clickableLink 正文链接是否可点（Instagram、TikTok 不可点，链接走 bio）
     * @param linkInText 链接是否放在正文末尾（Facebook、X）
     * @param ratios 推荐的图片比例
     */
    public record Limits(
            int maxTextLength,
            int maxHashtags,
            int minMedia,
            int maxMedia,
            boolean clickableLink,
            boolean linkInText,
            List<String> ratios) {}

    private static final Map<Platform, Limits> LIMITS = new EnumMap<>(Platform.class);

    static {
        LIMITS.put(Platform.PINTEREST, new Limits(500, 20, 1, 5, true, false, List.of("2:3", "1:1")));
        LIMITS.put(Platform.INSTAGRAM, new Limits(2200, 30, 1, 10, false, false, List.of("4:5", "1:1", "9:16")));
        LIMITS.put(Platform.FACEBOOK, new Limits(5000, 30, 0, 10, true, true, List.of("1:1", "4:5")));
        LIMITS.put(Platform.TIKTOK, new Limits(4000, 30, 1, 35, false, false, List.of("9:16")));
        LIMITS.put(Platform.X, new Limits(280, 10, 0, 4, true, true, List.of("1:1")));
    }

    private PlatformRules() {}

    public static Limits limits(Platform p) {
        return LIMITS.get(p);
    }

    /** 话题标签串（# 加标签，空格分隔；空列表为空串）。 */
    public static String hashtagLine(List<String> hashtags) {
        if (hashtags == null || hashtags.isEmpty()) {
            return "";
        }
        StringBuilder b = new StringBuilder();
        for (String h : hashtags) {
            if (!b.isEmpty()) {
                b.append(' ');
            }
            b.append('#').append(h);
        }
        return b.toString();
    }

    /** 按平台口径计算发布后的字符数（按 Unicode 码点）。 */
    public static int composedLength(Platform p, String text, List<String> hashtags, String linkUrl) {
        Limits l = limits(p);
        String t = text == null ? "" : text;
        int n = t.codePointCount(0, t.length());
        String tags = hashtagLine(hashtags);
        if (!tags.isEmpty()) {
            n += (n > 0 ? 1 : 0) + tags.codePointCount(0, tags.length());
        }
        if (l.linkInText() && linkUrl != null && !linkUrl.isBlank()) {
            n += 1 + (p == Platform.X ? X_LINK_LENGTH : linkUrl.length());
        }
        return n;
    }

    /** 规整话题标签：去 #、去空白与标点（只留字母数字下划线）、去重、保持顺序；空的丢弃。 */
    public static List<String> normalizeHashtags(List<String> raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        for (String r : raw) {
            if (r == null) {
                continue;
            }
            String s = r.strip().replaceFirst("^#+", "").replaceAll("[^\\p{L}\\p{N}_]", "");
            if (!s.isEmpty() && out.stream().noneMatch(x -> x.equalsIgnoreCase(s))) {
                out.add(s);
            }
        }
        return out;
    }

    /** 一个变体的限制问题（不含内容红线）：TEXT_TOO_LONG、TOO_MANY_HASHTAGS、TOO_MANY_MEDIA、MEDIA_REQUIRED。 */
    public static List<String> violations(
            Platform p, String text, List<String> hashtags, String linkUrl, int mediaCount) {
        Limits l = limits(p);
        List<String> out = new ArrayList<>();
        if (composedLength(p, text, hashtags, linkUrl) > l.maxTextLength()) {
            out.add("TEXT_TOO_LONG");
        }
        if (hashtags != null && hashtags.size() > l.maxHashtags()) {
            out.add("TOO_MANY_HASHTAGS");
        }
        if (mediaCount > l.maxMedia()) {
            out.add("TOO_MANY_MEDIA");
        }
        if (mediaCount < l.minMedia()) {
            out.add("MEDIA_REQUIRED");
        }
        return out;
    }

    /**
     * 截断正文使发布后的字符数不超过上限（AI 生成后用）：先减话题标签（从后往前去掉），仍超则在词边界截断正文并加省略号。
     *
     * @return 截断后的正文与保留的话题标签
     */
    public static Fitted fit(Platform p, String text, List<String> hashtags, String linkUrl) {
        Limits l = limits(p);
        List<String> tags = new ArrayList<>(normalizeHashtags(hashtags));
        while (tags.size() > l.maxHashtags()) {
            tags.removeLast();
        }
        String t = text == null ? "" : text.strip();
        while (!tags.isEmpty() && composedLength(p, t, tags, linkUrl) > l.maxTextLength()) {
            tags.removeLast();
        }
        if (composedLength(p, t, tags, linkUrl) > l.maxTextLength()) {
            int budget = l.maxTextLength() - (composedLength(p, "", tags, linkUrl)) - 1;
            t = truncate(t, Math.max(0, budget));
        }
        return new Fitted(t, List.copyOf(tags));
    }

    public record Fitted(String text, List<String> hashtags) {}

    /** 按码点截断到 max（含省略号），尽量在空白处断开。 */
    static String truncate(String s, int max) {
        if (s.codePointCount(0, s.length()) <= max) {
            return s;
        }
        if (max <= 1) {
            return "";
        }
        int end = s.offsetByCodePoints(0, max - 1);
        String head = s.substring(0, end);
        int ws = head.lastIndexOf(' ');
        if (ws > max / 2) {
            head = head.substring(0, ws);
        }
        return head.stripTrailing() + "…";
    }
}
