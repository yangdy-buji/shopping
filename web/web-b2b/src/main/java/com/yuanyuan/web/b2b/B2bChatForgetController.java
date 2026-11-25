package com.yuanyuan.web.b2b;

import com.yuanyuan.chat.api.ChatBuyerApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 让这个浏览器忘记聊天（共用电脑）：作废访客凭证并清 Cookie；登录不动，会话留给后台。 */
@Tag(name = "b2b-chat")
@RestController
@RequestMapping("/api/b2b/v1/chat")
@B2bFeature(B2bConfigController.CHAT_FLAG)
class B2bChatForgetController {

    private final ChatBuyerApi chat;
    private final B2bRateLimiter limiter;
    private final B2bVisitorCookie cookies;

    B2bChatForgetController(ChatBuyerApi chat, B2bRateLimiter limiter, B2bVisitorCookie cookies) {
        this.chat = chat;
        this.limiter = limiter;
        this.cookies = cookies;
    }

    @Operation(summary = "忘记这个浏览器的聊天：作废访客凭证、清 Cookie；重复调用也是 204")
    @PostMapping("/forget")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void forget(HttpServletRequest http, HttpServletResponse res) {
        limiter.check(B2bChatController.ACT, EdgeClient.ip(http), null);
        // 不走 identify：已登录时也只清凭证，不绑定
        chat.forget(B2bVisitorCookie.read(http));
        res.addHeader(HttpHeaders.SET_COOKIE, cookies.clear().toString());
    }
}
