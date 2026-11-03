package com.yuanyuan.notification.application;

import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.notification.infrastructure.InboxMapper;
import com.yuanyuan.notification.infrastructure.InboxMessageRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 站内信投递（变更 iteration-4 #311）：写本模块 inbox_message，不经渠道模块；以发送日志消息号 INSERT IGNORE（重投不重复写）。
 * 标题 = 模板 subject，正文 = 模板 body（超长截断），link = 模板变量 link（只接受站内相对路径）。
 */
@Component
class InboxDeliverer implements ChannelDeliverer {

    static final String PROVIDER = "inbox";

    private final InboxMapper inbox;
    private final IdGenerator ids;
    private final Clock clock;

    InboxDeliverer(InboxMapper inbox, IdGenerator ids, Clock clock) {
        this.inbox = inbox;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public Set<MessageChannel> channels() {
        return EnumSet.of(MessageChannel.INBOX);
    }

    @Override
    public SendReceipt deliver(Delivery d) {
        InboxMessageRow row = new InboxMessageRow();
        row.id = ids.nextId();
        row.messageNo = d.messageNo();
        row.recipientType = d.recipientType();
        row.recipientId = d.recipientId();
        row.sellerId = 0L;
        row.category = d.category() == null ? "TRANSACTIONAL" : d.category();
        row.title = truncate(d.subject() == null ? "" : d.subject(), 255);
        row.body = truncate(d.body() == null ? "" : d.body(), 2000);
        row.link = safeLink(d.link());
        row.bizType = "";
        row.bizNo = "";
        row.createdAt = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        inbox.insertIgnore(row);
        return new SendReceipt(MessageChannel.INBOX, PROVIDER, d.messageNo());
    }

    /** 只接受以单个 “/” 开头的站内路径（防开放跳转）；其他一律置空。 */
    static String safeLink(String link) {
        if (link == null
                || link.length() > 512
                || !link.startsWith("/")
                || link.startsWith("//")
                || link.contains("\\")) {
            return "";
        }
        return link;
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
