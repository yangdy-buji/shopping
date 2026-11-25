package com.yuanyuan.web.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.BuyerQuoteApi;
import com.yuanyuan.b2b.api.ContactApi;
import com.yuanyuan.b2b.api.InquiryApi;
import com.yuanyuan.b2b.api.InquiryApi.MyInquiry;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.OpportunityStatus.BuyerStatus;
import com.yuanyuan.chat.api.ChatBuyerApi;
import com.yuanyuan.chat.api.ChatError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;

/** 没有报价实现（BuyerQuoteApi 可选）时：列表为空、PDF 404；编号类 id 输出成字符串。 */
class B2bMeControllerTest {

    @SuppressWarnings("unchecked")
    final ObjectProvider<BuyerQuoteApi> none = mock(ObjectProvider.class);

    final InquiryApi inquiries = mock(InquiryApi.class);
    boolean chatOn = true;

    /** 缺省：会话归本人。 */
    final ChatBuyerApi chat = mock(ChatBuyerApi.class);

    final B2bMeController me = new B2bMeController(
            mock(ContactApi.class), inquiries, none, mock(B2bRateLimiter.class), chat, (key, ctx) -> chatOn);

    @Test
    void withoutAQuoteImplementationThereAreNoQuotes() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        Instant now = Instant.now();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(
                                SessionPrincipal.B2B_CONTACT, 7, null, null, Set.of(), now, now.plusSeconds(60), 0));
        when(inquiries.myInquiry(7, "IQ1"))
                .thenReturn(new MyInquiry(
                        "IQ1",
                        InquiryType.WHOLESALE,
                        BuyerStatus.RECEIVED,
                        now,
                        "US",
                        null,
                        null,
                        "hi",
                        List.of(),
                        List.of(),
                        List.of(),
                        9007199254740993L,
                        false));
        var d = me.inquiry("IQ1", http);
        assertThat(d.quotes()).isEmpty();
        assertThat(d.chatSessionId()).isEqualTo("9007199254740993");
        // 聊天关着：不给
        chatOn = false;
        assertThat(me.inquiry("IQ1", http).chatSessionId()).isNull();
        chatOn = true;
        // 会话不归本人（或已匿名化）：不给
        when(chat.session(any(), anyLong())).thenThrow(new BizException(ChatError.CHAT_NOT_FOUND));
        assertThat(me.inquiry("IQ1", http).chatSessionId()).isNull();
        assertThatThrownBy(() -> me.pdf("QT1", http))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(B2bError.B2B_NOT_FOUND.code()));
    }
}
