package com.yuanyuan.chat.application;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 会话变更的通知：提交后先唤醒本实例的连接（不经 Redis），再广播给其他实例。 */
@Component
class ChatChanges {

    private final ChatStreamHub hub;
    private final ChatWake wake;

    ChatChanges(ChatStreamHub hub, ChatWake wake) {
        this.hub = hub;
        this.wake = wake;
    }

    void changed(long sessionId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    notifyNow(sessionId);
                }
            });
        } else {
            notifyNow(sessionId);
        }
    }

    private void notifyNow(long sessionId) {
        hub.wake(sessionId);
        wake.broadcast(sessionId);
    }
}
