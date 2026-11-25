package com.yuanyuan.agent.domain;

import java.util.Optional;
import java.util.Set;

/**
 * 可以用对话个人信息模式（{@code PiiMode.CONVERSATION}）与公开变量（{@code publicVariables}）的技能名单（B2B 贸易站，b2b-#21）。
 *
 * <p>不放进 {@link AgentSkill}：该枚举的每个技能都要对应一个动作，对话技能没有动作（回复由站点自己发、不走动作网关）。偏离设计写法，护栏等价：
 * 网关运行时核对技能与角色，名单外一律 {@code AGT_PII_MODE_NOT_ALLOWED}。
 */
public enum ConversationSkill {
    /** 对话答复：{@code catalog}（可售商品目录）、{@code kb}（知识库）是公开文本，不查个人信息。 */
    B2B_CHAT_REPLY("b2b-chat-reply", "b2b-chat", "STANDARD", Set.of("catalog", "kb")),
    /** 对话答复发出前的复核（b2b-#35）：只给结构化判定，不产生任何文字给买家。 */
    B2B_CHAT_REVIEW("b2b-chat-review", "b2b-chat", "LIGHT", Set.of("catalog", "kb")),
    /** 对话总结（给业务员看）。 */
    B2B_CHAT_SUMMARY("b2b-chat-summary", "b2b-chat", "STANDARD", Set.of()),
    /** 对话互译。 */
    CHAT_TRANSLATE("chat-translate", "b2b-chat", "LIGHT", Set.of());

    private final String code;
    private final String role;
    private final String tier;
    private final Set<String> allowedPublicVariables;

    ConversationSkill(String code, String role, String tier, Set<String> allowedPublicVariables) {
        this.code = code;
        this.role = role;
        this.tier = tier;
        this.allowedPublicVariables = allowedPublicVariables;
    }

    public String code() {
        return code;
    }

    public String role() {
        return role;
    }

    public String tier() {
        return tier;
    }

    /** 该技能可以声明为公开的变量名。 */
    public Set<String> allowedPublicVariables() {
        return allowedPublicVariables;
    }

    /** 只按技能编码找（核对档位用）。 */
    public static Optional<ConversationSkill> byCode(String skill) {
        for (ConversationSkill s : values()) {
            if (s.code.equals(skill)) {
                return Optional.of(s);
            }
        }
        return Optional.empty();
    }

    /** 技能编码与角色都对得上才返回。 */
    public static Optional<ConversationSkill> find(String skill, String role) {
        for (ConversationSkill s : values()) {
            if (s.code.equals(skill) && s.role.equals(role)) {
                return Optional.of(s);
            }
        }
        return Optional.empty();
    }
}
