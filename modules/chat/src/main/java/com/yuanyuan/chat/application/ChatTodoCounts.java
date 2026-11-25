package com.yuanyuan.chat.application;

import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 工作台待办：待跟进的聊天会话数。 */
@Component
class ChatTodoCounts implements TodoCountApi {

    static final String PENDING = "CHAT_PENDING";

    private final ChatSessionRepository sessions;

    ChatTodoCounts(ChatSessionRepository sessions) {
        this.sessions = sessions;
    }

    @Override
    public Set<String> types() {
        return Set.of(PENDING);
    }

    @Override
    public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (requested(types).contains(PENDING)) {
            out.put(PENDING, sessions.countFollowup());
        }
        return out;
    }
}
