package com.yuanyuan.chat.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.agent.api.AiCallCommand;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 接待回答提示词 v2（变更 5-#795）：中文回答用全角标点；正文的 SHA-256 与迁移登记一致（网关读取时核对，不一致即拒绝调用）。 */
class ChatPromptsTest {

    static final String MIGRATION = "V202612229513__agent__b2b_chat_reply_prompt_v2.sql";

    static byte[] resource(String path) throws Exception {
        try (InputStream in = ChatPromptsTest.class.getResourceAsStream(path)) {
            assertThat(in).as(path).isNotNull();
            return in.readAllBytes();
        }
    }

    @Test
    void replyUsesV2AndOtherPromptsStayOnV1() {
        AiCallCommand reply = ChatPrompts.reply("c", "k", "", "", "hi", List.of());
        assertThat(reply.promptCode()).isEqualTo("b2b-chat-reply");
        assertThat(reply.promptVersion()).isEqualTo(2);
        assertThat(ChatPrompts.review("c", "k", "m", "a").promptVersion()).isEqualTo(1);
        assertThat(ChatPrompts.summary("", "t").promptVersion()).isEqualTo(1);
        assertThat(ChatPrompts.translate("s", "zh").promptVersion()).isEqualTo(1);
    }

    @Test
    void v2AsksForFullWidthChinesePunctuationAndOtherwiseMatchesV1() throws Exception {
        String v1 = new String(resource("/prompts/b2b-chat-reply/v1.md"), StandardCharsets.UTF_8);
        String v2 = new String(resource("/prompts/b2b-chat-reply/v2.md"), StandardCharsets.UTF_8);
        assertThat(v2).contains("When you answer in Chinese, use full-width Chinese punctuation");
        for (String p : List.of("，", "。", "？", "！", "：", "；")) {
            assertThat(v2).contains(p);
        }
        // 只多了这一条
        List<String> added =
                v2.lines().filter(l -> !v1.lines().toList().contains(l)).toList();
        assertThat(added).hasSize(1);
        assertThat(v1.lines().filter(l -> !v2.lines().toList().contains(l))).isEmpty();
    }

    /** 后台估系统提示大小读的是回答实际用的那一版（review 2026-12-19 Q-02）。 */
    @Test
    void replyInstructionsReadTheVersionTheReplyUses() throws Exception {
        String v2 = new String(resource("/prompts/b2b-chat-reply/v2.md"), StandardCharsets.UTF_8);
        assertThat(ChatPrompts.replyInstructions())
                .isEqualTo(v2)
                .contains("When you answer in Chinese, use full-width Chinese punctuation");
    }

    @Test
    void v2HashIsRegisteredByTheMigration() throws Exception {
        String sha = HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(resource("/prompts/b2b-chat-reply/v2.md")));
        Path migration = Path.of("../../db/migration", MIGRATION);
        assertThat(migration).exists();
        String sql = Files.readString(migration, StandardCharsets.UTF_8);
        assertThat(sql).contains("'b2b-chat-reply', 2, '" + sha + "'");
    }
}
