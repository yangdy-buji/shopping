package com.yuanyuan.chat.application;

import java.util.Locale;

/** 展示用会话号：前缀 + 雪花 id 的 36 进制（同 b2b 的编号写法）。 */
final class ChatNumbers {

    private ChatNumbers() {}

    static String sessionNo(long id) {
        return "CH" + Long.toString(id, 36).toUpperCase(Locale.ROOT);
    }
}
