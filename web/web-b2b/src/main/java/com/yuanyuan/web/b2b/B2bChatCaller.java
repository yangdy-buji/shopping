package com.yuanyuan.web.b2b;

import com.yuanyuan.chat.api.ChatBuyerApi;
import com.yuanyuan.chat.api.ChatBuyerApi.Identity;
import com.yuanyuan.chat.api.ChatCaller;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

/** 聊天的调用方：访客 Cookie + 已登录的联系人；登录后首次带来的访客凭证在这里绑定并换发。 */
@Component
class B2bChatCaller {

    private final ChatBuyerApi chat;
    private final B2bVisitor visitor;
    private final B2bVisitorCookie cookies;

    B2bChatCaller(ChatBuyerApi chat, B2bVisitor visitor, B2bVisitorCookie cookies) {
        this.chat = chat;
        this.visitor = visitor;
        this.cookies = cookies;
    }

    ChatCaller of(HttpServletRequest http, HttpServletResponse res) {
        Identity me = chat.identify(new ChatCaller(B2bVisitorCookie.read(http), visitor.contactId(http)));
        if (me.newVisitorToken() != null) {
            res.addHeader(
                    HttpHeaders.SET_COOKIE, cookies.of(me.newVisitorToken()).toString());
        }
        return me.caller();
    }
}
