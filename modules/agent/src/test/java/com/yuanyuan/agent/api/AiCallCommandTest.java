package com.yuanyuan.agent.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.agent.domain.ConversationSkill;
import com.yuanyuan.spi.BizContext;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AiCallCommandTest {

    static final BizContext BIZ = BizContext.of("self.vsmall.2c");

    @Test
    void oldConstructorsDefaultToStrictWithoutHistory() {
        AiCallCommand c = new AiCallCommand(BIZ, "cs", "s", "p", 1, Map.of(), Optional.empty(), "LIGHT");
        assertThat(c.history()).isEmpty();
        assertThat(c.piiMode()).isEqualTo(PiiMode.STRICT);
        assertThat(c.publicVariables()).isEmpty();
        AiCallCommand withTools = new AiCallCommand(BIZ, "cs", "s", "p", 1, Map.of(), null, null, 0, null, null);
        assertThat(withTools.piiMode()).isEqualTo(PiiMode.STRICT);
        assertThat(withTools.history()).isEmpty();
    }

    @Test
    void historyMustStartWithUser() {
        List<AiTurn> bad = List.of(new AiTurn(AiTurn.Role.ASSISTANT, "hi"));
        assertThatThrownBy(() -> new AiCallCommand(
                        BIZ, "b2b-chat", "b2b-chat-reply", "p", 1, Map.of(), null, null, 0, null, bad, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        AiCallCommand ok = new AiCallCommand(
                BIZ,
                "b2b-chat",
                "b2b-chat-reply",
                "p",
                1,
                Map.of(),
                null,
                null,
                0,
                null,
                List.of(new AiTurn(AiTurn.Role.USER, "hi")),
                PiiMode.CONVERSATION,
                Set.of("kb"));
        assertThat(ok.history()).hasSize(1);
        assertThat(ok.toString()).doesNotContain("hi]").contains("history=1", "CONVERSATION");
    }

    @Test
    void conversationSkillRegistry() {
        assertThat(ConversationSkill.find("b2b-chat-reply", "b2b-chat"))
                .get()
                .extracting(ConversationSkill::allowedPublicVariables)
                .isEqualTo(Set.of("catalog", "kb"));
        assertThat(ConversationSkill.find("b2b-chat-summary", "b2b-chat").get().allowedPublicVariables())
                .isEmpty();
        assertThat(ConversationSkill.find("chat-translate", "b2b-chat").get().tier())
                .isEqualTo("LIGHT");
        assertThat(ConversationSkill.find("b2b-chat-review", "b2b-chat")).get().satisfies(s -> {
            assertThat(s.tier()).isEqualTo("LIGHT");
            assertThat(s.allowedPublicVariables()).containsExactlyInAnyOrder("catalog", "kb");
        });
        assertThat(ConversationSkill.find("b2b-chat-review", "cs")).isEmpty();
        assertThat(ConversationSkill.find("b2b-chat-reply", "cs")).isEmpty();
        assertThat(ConversationSkill.find("cs-classify", "b2b-chat")).isEmpty();
    }

    @Test
    void turnTextMustNotBeBlank() {
        assertThatThrownBy(() -> new AiTurn(AiTurn.Role.USER, "  ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AiTurn(AiTurn.Role.USER, "")).isInstanceOf(IllegalArgumentException.class);
    }
}
