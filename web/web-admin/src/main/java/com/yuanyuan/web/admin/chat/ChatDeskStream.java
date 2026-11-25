package com.yuanyuan.web.admin.chat;

import com.yuanyuan.chat.api.ChatAgentSessionView;
import com.yuanyuan.chat.api.ChatMessageView;
import com.yuanyuan.chat.api.ChatStreamListener;
import java.io.IOException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

/** 写到后台的 SSE；同一个虚拟线程按序调用。 */
final class ChatDeskStream implements ChatStreamListener<ChatAgentSessionView> {

    private final SseEmitter emitter;
    private final JsonMapper json;
    private final ChatAdminSupport.Names names;
    private final Function<ChatAgentSessionView, ?> session;
    private final BooleanSupplier allowed;

    ChatDeskStream(
            SseEmitter emitter,
            JsonMapper json,
            ChatAdminSupport.Names names,
            Function<ChatAgentSessionView, ?> session,
            BooleanSupplier allowed) {
        this.emitter = emitter;
        this.json = json;
        this.names = names;
        this.session = session;
        this.allowed = allowed;
    }

    @Override
    public void onMessage(ChatMessageView m) throws IOException {
        emitter.send(SseEmitter.event()
                .id(Integer.toString(m.seq()))
                .name("message")
                .data(json.writeValueAsString(names.message(m)), MediaType.TEXT_PLAIN));
    }

    /** 译文补上的同一条：不带 id 行，否则浏览器的 Last-Event-ID 会倒退，重连会重放。 */
    @Override
    public void onUpdate(ChatMessageView m) throws IOException {
        emitter.send(SseEmitter.event()
                .name("message")
                .data(json.writeValueAsString(names.message(m)), MediaType.TEXT_PLAIN));
    }

    @Override
    public void onSession(ChatAgentSessionView v) throws IOException {
        emitter.send(SseEmitter.event()
                .name("session")
                .data(json.writeValueAsString(session.apply(v)), MediaType.TEXT_PLAIN));
    }

    @Override
    public void onPing() throws IOException {
        emitter.send(SseEmitter.event().name("ping").data("{}", MediaType.TEXT_PLAIN));
    }

    @Override
    public boolean allowed() {
        return allowed.getAsBoolean();
    }

    @Override
    public void onEnd() {
        emitter.complete();
    }
}
