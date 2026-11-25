package com.yuanyuan.chat.application;

import com.yuanyuan.events.b2b.ContactAnonymized;
import com.yuanyuan.events.b2b.InquirySubmitted;
import java.util.Set;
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

    /**
     * 联系人已匿名化：名下会话，以及只提交过联系方式、没有登录的会话。各会话一个事务，一条失败不耽误别的，最后抛出由补投接着做。
     * 留存到期的，名下而仍由别的联系人提交过询盘的只解除归属，等那位联系人到期再清。
     */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(ContactAnonymized e) {
        Set<Long> explicit = Set.copyOf(e.chatSessionIds());
        boolean retention = ContactAnonymized.RETENTION.equals(e.trigger());
        RuntimeException failed = null;
        try {
            privacy.anonymizeContact(e.contactId(), retention ? explicit : null);
        } catch (RuntimeException ex) {
            failed = ex;
        }
        for (long id : e.chatSessionIds()) {
            try {
                privacy.anonymizeSession(id);
            } catch (RuntimeException ex) {
                failed = ex;
            }
        }
        if (failed != null) {
            throw failed;
        }
    }

    /** 询盘已落库：记下提交的联系人；会话还没挂上商机（提交后进程退出、挂接失败）就补挂，已有的不动。 */
    @ApplicationModuleListener
    void on(InquirySubmitted e) {
        if (e.chatSessionId() != null) {
            buyers.inquirySubmitted(e.chatSessionId(), e.contactId(), e.opportunityNo());
        }
    }
}
