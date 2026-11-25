package com.yuanyuan.chat.application;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * 复核模型的判定（技能 b2b-chat-review 的输出）：任一为真就不能发。读不出六个布尔的一律当作没有判定，由调用方按没过处理。
 *
 * @param reason 给人排查用，可能带着回答里的字：不进日志、不回传给模型
 */
record ChatReviewVerdict(Set<Flag> flags, String reason) {

    static final int REASON_MAX = 120;

    enum Flag {
        COMMITMENT("commitment"),
        UNSUPPORTED_CLAIM("unsupportedClaim"),
        SOURCING("sourcing"),
        CLAIMED_ACTION("claimedAction"),
        WRONG_LANGUAGE("wrongLanguage"),
        CONTACT("contact");

        private final String field;

        Flag(String field) {
            this.field = field;
        }

        String field() {
            return field;
        }
    }

    boolean passed() {
        return flags.isEmpty();
    }

    /** 只因承诺或没有依据的说法没过（换“需书面确认”文案）。 */
    boolean onlyCommercial() {
        return !passed() && Set.of(Flag.COMMITMENT, Flag.UNSUPPORTED_CLAIM).containsAll(flags);
    }

    /** 六个字段都是布尔才算数。 */
    static Optional<ChatReviewVerdict> parse(String text) {
        JsonNode n;
        try {
            n = ChatViews.JSON.readTree(text);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
        if (n == null || !n.isObject()) {
            return Optional.empty();
        }
        Set<Flag> flags = EnumSet.noneOf(Flag.class);
        for (Flag f : Flag.values()) {
            JsonNode v = n.get(f.field);
            if (v == null || !v.isBoolean()) {
                return Optional.empty();
            }
            if (v.asBoolean()) {
                flags.add(f);
            }
        }
        String reason = n.path("reason").asString("");
        return Optional.of(new ChatReviewVerdict(
                Set.copyOf(flags), reason.length() > REASON_MAX ? reason.substring(0, REASON_MAX) : reason));
    }
}
