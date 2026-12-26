package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.application.StaffDirectory.Roster;
import com.yuanyuan.b2b.application.StaffDirectory.Staff;
import com.yuanyuan.b2b.infrastructure.InquiryRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository.MailPoint;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository.OpportunityRow;
import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.events.b2b.OpportunityCreated;
import com.yuanyuan.events.b2b.OpportunityMovedToSales;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/** 新商机的内部邮件：发给负责人；没有负责人（或已停用）发给全部主管，没有主管发运营邮箱。不含联系人与留言；市场是访客填的，先掩码、去掉网址再放。 */
@Component
@NoLockRetry
class OpportunityMailListener {

    private static final Logger log = LoggerFactory.getLogger(OpportunityMailListener.class);

    /** 同一联系人 24 小时内逐条发信的上限。 */
    static final int MAILS_PER_CONTACT_A_DAY = 10;

    /** 带协议或 www 的；IPv4；任何「标签.标签」且末标签是 2 个以上字母（或 punycode）。都连同端口、路径。宁可多去。 */
    private static final Pattern LINK =
            Pattern.compile("(?iu)(?<![\\p{L}\\p{N}-])(?:(?:[a-z][a-z0-9+.-]*://|www[.．｡])\\S*"
                    + "|(?:\\d{1,3}[.．｡]){3}\\d{1,3}(?![\\p{L}\\p{N}])(?:[:/?#]\\S*)?"
                    + "|(?:[\\p{L}\\p{N}_-]+[.．｡])+(?:xn--[a-z0-9-]+|\\p{L}{2,})(?![\\p{L}\\p{N}])(?:[:/?#]\\S*)?)");

    private final OpportunityRepository opportunities;
    private final InquiryRepository inquiries;
    private final StaffDirectory staff;
    private final B2bMails mails;
    private final IdGenerator ids;
    private final Clock clock;
    private final String opsEmail;

    OpportunityMailListener(
            OpportunityRepository opportunities,
            InquiryRepository inquiries,
            StaffDirectory staff,
            B2bMails mails,
            IdGenerator ids,
            Clock clock,
            @Value("${shop.notification.ops-email:}") String opsEmail) {
        this.ids = ids;
        this.clock = clock;
        this.opsEmail = opsEmail == null ? "" : opsEmail.strip();
        this.opportunities = opportunities;
        this.inquiries = inquiries;
        this.staff = staff;
        this.mails = mails;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(OpportunityCreated e) {
        OpportunityRow o = opportunities.findByNo(e.bizNo()).orElse(null);
        if (o == null) {
            return;
        }
        // 同一联系人一天内反复提交：商机照建，前 10 条之后不再逐条发信（后台列表看得到）
        if (mayMail(o, new MailPoint(o.createdAt(), o.id()))) {
            send(o, "b2b-opp:" + o.id());
        }
    }

    /** 同一条商机升队列后再发一次，幂等键不同；与新商机信合计计数。 */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(OpportunityMovedToSales e) {
        OpportunityRow o = opportunities.findByNo(e.bizNo()).orElse(null);
        if (o == null) {
            return;
        }
        // 用时间线那一行的时间，不用 occurredAt：两者差不到 1 毫秒，会把紧跟着建的下一条商机算进来。
        // 商机又被合并过、按一跳找不到那一行时退回 occurredAt
        MailPoint at = opportunities
                .movedToSalesAt(o)
                .orElseGet(
                        () -> new MailPoint(LocalDateTime.ofInstant(e.occurredAt(), ZoneOffset.UTC), Long.MAX_VALUE));
        if (mayMail(o, at)) {
            send(o, "b2b-opp-sales:" + o.id());
        }
    }

    private boolean mayMail(OpportunityRow o, MailPoint at) {
        if (opportunities.mailsOfContact(o.contactId(), at.at().minusHours(24), at) <= MAILS_PER_CONTACT_A_DAY) {
            return true;
        }
        opportunities.insertEventOnce(
                ids.nextId(),
                o.id(),
                "EMAIL",
                o.id(),
                "{\"mail\":\"STAFF_NEW_OPPORTUNITY\",\"skipped\":\"DAILY_LIMIT\"}",
                LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        return false;
    }

    private void send(OpportunityRow o, String requestId) {
        List<Recipient> to = recipients(o);
        if (to.isEmpty()) {
            log.warn("b2b opportunity {} has nobody to notify", o.opportunityNo());
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("opportunityNo", o.opportunityNo());
        v.put("inquiryType", typeText(InquiryType.valueOf(o.type())));
        v.put("source", sourceText(InquirySource.valueOf(o.source())));
        v.put("market", withoutLinks(PiiMasker.scrub(o.market())));
        v.put("items", mails.items(inquiries.itemsOfOpportunity(o.id()), "zh"));
        v.put("opportunityUrl", mails.opportunityUrl(o.opportunityNo()));
        RuntimeException failed = null;
        for (Recipient r : to) {
            try {
                mails.newOpportunity(r.staffId(), r.email(), requestId, v);
            } catch (RuntimeException ex) {
                // 一个人发不出去不耽误别人；抛出让事件补投，已发出的按发送日志不重复
                failed = ex;
            }
        }
        if (failed != null) {
            throw failed;
        }
    }

    private record Recipient(long staffId, String email) {}

    /** 负责人；没有（或已停用）则全部主管；连主管都没有则运营邮箱。 */
    private List<Recipient> recipients(OpportunityRow o) {
        Roster roster = staff.roster();
        List<Staff> to = o.ownerId() == null
                ? roster.leads()
                : roster.owner(o.ownerId()).map(List::of).orElseGet(roster::leads);
        List<Recipient> out = to.stream()
                .filter(s -> s.email() != null && !s.email().isBlank())
                .map(s -> new Recipient(s.id(), s.email()))
                .toList();
        return !out.isEmpty() || opsEmail.isEmpty() ? out : List.of(new Recipient(0L, opsEmail));
    }

    /** 邮件客户端会把网址变成可点的链接：访客填的文字里不留。 */
    static String withoutLinks(String text) {
        return text == null ? "" : LINK.matcher(text).replaceAll("[链接]");
    }

    private static String typeText(InquiryType t) {
        return switch (t) {
            case WHOLESALE -> "批发采购";
            case CUSTOM_OEM -> "定制 / OEM";
            case RETAIL_CHANNEL -> "零售渠道合作";
            case DISTRIBUTION -> "分销代理";
            case SUPPLIER_BRAND -> "供应商或品牌合作";
            case OTHER -> "其他";
        };
    }

    private static String sourceText(InquirySource s) {
        return switch (s) {
            case FORM -> "站点表单";
            case CHAT -> "在线聊天";
            case MANUAL -> "后台手工";
        };
    }
}
