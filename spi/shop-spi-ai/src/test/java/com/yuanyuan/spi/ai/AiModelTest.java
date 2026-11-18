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
        assertThat(spec.version()).isEqualTo("1.0");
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
}
