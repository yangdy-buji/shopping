package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.application.StaffDirectory.Roster;
import com.yuanyuan.b2b.application.StaffDirectory.Staff;
import com.yuanyuan.b2b.infrastructure.InquiryRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository.OpportunityRow;
import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.events.b2b.OpportunityCreated;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/** 新商机的内部邮件：发给负责人；没有负责人（或已停用）发给全部主管。不含联系人与留言；市场是访客填的，先掩码再放。 */
@Component
@NoLockRetry
class OpportunityMailListener {

    private static final Logger log = LoggerFactory.getLogger(OpportunityMailListener.class);

    private final OpportunityRepository opportunities;
    private final InquiryRepository inquiries;
    private final StaffDirectory staff;
    private final B2bMails mails;

    OpportunityMailListener(
            OpportunityRepository opportunities, InquiryRepository inquiries, StaffDirectory staff, B2bMails mails) {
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
        Roster roster = staff.roster();
        List<Staff> to = o.ownerId() == null
                ? roster.leads()
                : roster.owner(o.ownerId()).map(List::of).orElseGet(roster::leads);
        to = to.stream().filter(s -> s.email() != null && !s.email().isBlank()).toList();
        if (to.isEmpty()) {
            log.warn("b2b opportunity {} has nobody to notify", o.opportunityNo());
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("opportunityNo", o.opportunityNo());
        v.put("inquiryType", typeText(InquiryType.valueOf(o.type())));
        v.put("source", sourceText(InquirySource.valueOf(o.source())));
        v.put("market", PiiMasker.scrub(o.market()));
        v.put("items", mails.items(inquiries.itemsOfOpportunity(o.id()), "zh"));
        v.put("opportunityUrl", mails.opportunityUrl(o.opportunityNo()));
        RuntimeException failed = null;
        for (Staff s : to) {
            try {
                mails.newOpportunity(s.id(), s.email(), o.id(), v);
            } catch (RuntimeException ex) {
                // 一个人发不出去不耽误别人；抛出让事件补投，已发出的按发送日志不重复
                failed = ex;
            }
        }
        if (failed != null) {
            throw failed;
        }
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
