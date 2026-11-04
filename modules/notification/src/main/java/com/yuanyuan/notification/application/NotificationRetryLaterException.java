package com.yuanyuan.notification.application;

/**
 * 这次补投没有结果（还没到下一次尝试时间，或另一方正在发）：抛给事件发布登记，让事件保持未完成。
 * 补投每分钟一轮，是预期内的路径，不带堆栈。
 */
class NotificationRetryLaterException extends RuntimeException {

    NotificationRetryLaterException(String messageNo) {
        super("notification not due for retry yet: messageNo=" + messageNo, null, false, false);
    }
}
