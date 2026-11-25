package com.yuanyuan.chat.application;

import com.yuanyuan.events.b2b.ContactAnonymized;
import com.yuanyuan.events.b2b.InquirySubmitted;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/** 订阅 b2b-events。事件与业务同事务落库、失败补投，所以都要幂等。 */
@Component("chatB2bEventListener")
class B2bEventListener {

    private final ChatPrivacy privacy;
    private final ChatBuyerService buyers;

    B2bEventListener(ChatPrivacy privacy, ChatBuyerService buyers) {
        this.privacy = privacy;
        this.buyers = buyers;
    }

    /** 联系人已匿名化：名下会话，以及只提交过联系方式、没有登录的会话。各会话一个事务，中途失败由补投接着做。 */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(ContactAnonymized e) {
        privacy.anonymizeContact(e.contactId());
        e.chatSessionIds().forEach(privacy::anonymizeSession);
    }

    /** 询盘已落库而会话还没挂上商机（提交后进程退出、挂接失败）：补挂。已挂的不变。 */
    @ApplicationModuleListener
    void on(InquirySubmitted e) {
        if (e.chatSessionId() != null) {
            buyers.attachIfPresent(e.chatSessionId(), e.opportunityNo());
        }
    }
}
