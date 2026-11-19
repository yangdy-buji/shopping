package com.yuanyuan.spi.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.SpiContract;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class AiModelTest {

    static final String SECRET_TEXT = "order 1001 for Jane";

    @Test
    void contractIsAnnotated() {
        SpiContract spec = AiModelProvider.class.getAnnotation(SpiContract.class);
        assertThat(spec.capability()).isEqualTo("ai");
        assertThat(spec.version()).isEqualTo("1.1");
    }

    @Test
    void requestNormalizesAndValidates() {
        CompletionRequest r = new CompletionRequest(
                ModelTier.LIGHT, null, null, true, List.of(Message.user("hi")), Optional.of(" "), 10, "");
        assertThat(r.model()).isEmpty();
        assertThat(r.systemPrompt()).isEmpty();
        assertThat(r.outputJsonSchema()).isEmpty();
        assertThat(r.effort()).isNull();
        assertThat(r.structured()).isFalse();

        assertThatThrownBy(() -> CompletionRequest.of(ModelTier.LIGHT, null, "", false, "x", null, 0, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CompletionRequest.of(ModelTier.LIGHT, null, "", false, "x", null, 10, "extreme"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CompletionRequest(
                        ModelTier.LIGHT, null, "", false, List.of(Message.assistant("x")), null, 10, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CompletionRequest(ModelTier.LIGHT, null, "", false, List.of(), null, 10, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void toStringDoesNotLeakPromptsOrOutput() {
        CompletionRequest r = CompletionRequest.of(
                ModelTier.STANDARD, "m", SECRET_TEXT, true, SECRET_TEXT, "{\"type\":\"object\"}", 10, "high");
        CompletionResult res = new CompletionResult("m", SECRET_TEXT, Usage.ZERO, StopReasons.END_TURN);
        assertThat(r.toString()).doesNotContain(SECRET_TEXT).contains("structured=true");
        assertThat(res.toString()).doesNotContain(SECRET_TEXT);
        assertThat(Message.user(SECRET_TEXT).toString()).doesNotContain(SECRET_TEXT);
    }

    @Test
    void refusalIsAResultNotAnError() {
        CompletionResult res = new CompletionResult("m", null, Usage.ZERO, StopReasons.REFUSAL);
        assertThat(res.refused()).isTrue();
        assertThat(res.text()).isEmpty();
    }

    @Test
    void batchModels() {
        CompletionRequest r = CompletionRequest.of(ModelTier.LIGHT, null, "", false, "x", null, 10, null);
        assertThat(new BatchItem("a-1_B", r).customId()).isEqualTo("a-1_B");
        assertThatThrownBy(() -> new BatchItem("has space", r)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BatchItem("x".repeat(65), r)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BatchItemResult("a", BatchItemResult.Outcome.SUCCEEDED, Optional.empty(), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new BatchItemResult("a", BatchItemResult.Outcome.EXPIRED, null, null).errorType())
                .isEmpty();
        assertThat(new BatchStatus("b", BatchStatus.State.ENDED, 0, 1, 0, 0, 0).ended())
                .isTrue();
        assertThatThrownBy(() -> new Usage(-1, 0, 0, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    /** 契约 1.1（平台 SPI 计划 X1-1）：服务端工具、引用与次数；1.0 的构造器照旧可用。 */
    @Test
    void serverToolsCitationsAndUsage() {
        CompletionRequest plain = CompletionRequest.of(ModelTier.LIGHT, null, "", false, SECRET_TEXT, null, 10, null);
        assertThat(plain.serverTools()).isEmpty();
        assertThat(plain.usesServerTools()).isFalse();
        CompletionRequest web = plain.withServerTools(List.of(ServerTool.webSearch(5)));
        assertThat(web.usesServerTools()).isTrue();
        assertThat(web.toString()).contains("serverTools=1").doesNotContain(SECRET_TEXT);
        assertThatThrownBy(() -> ServerTool.webSearch(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ServerTool.webSearch(21)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new ServerTool(ServerTool.Type.WEB_FETCH, 1, java.util.Arrays.asList(" a.com ", null, ""))
                        .allowedDomains())
                .containsExactly("a.com");
        CompletionResult old = new CompletionResult("m", "t", Usage.ZERO, "end_turn");
        assertThat(old.citations()).isEmpty();
        assertThat(old.serverToolUsage()).isEqualTo(ServerToolUsage.NONE);
        Citation c = new Citation("https://a.example", null, SECRET_TEXT);
        assertThat(c.toString()).doesNotContain(SECRET_TEXT);
        assertThatThrownBy(() -> new ServerToolUsage(-1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(AiCapability.valueOf("SERVER_TOOLS")).isNotNull();
    }
}
