package com.yuanyuan.cs.application;

import com.yuanyuan.channel.open.api.SupportToolApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.cs.api.CaseChannel;
import com.yuanyuan.cs.api.CaseEventView;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.CsError;
import com.yuanyuan.cs.api.CsIntegrationApi;
import com.yuanyuan.cs.api.CsSidebarApi;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.cs.api.RequesterType;
import com.yuanyuan.cs.domain.BuyerToken;
import com.yuanyuan.cs.domain.CaseVisibility;
import com.yuanyuan.cs.infrastructure.BindingMapper;
import com.yuanyuan.cs.infrastructure.CaseRow;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.BuyerOrderTab;
import com.yuanyuan.user.api.BuyerLookupApi;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 外部客服工具接入（设计 §3.1；变更 iteration-3 #19、#20；用户决定 #3）：
 * <ul>
 *   <li>onTicketEvent：按 provider + ticketId 查绑定，无则建 INQUIRY 工单（渠道 CHAT）并绑定；买家令牌优先识别买家（令牌中的订单号须属于该买家），
 *       其次按邮箱哈希经用户模块 BuyerLookupApi 识别（iteration-4 #310），仍未识别为 GUEST 并把联系方式加密存 cs_contact；坐席消息记首次响应、客户消息记请求方回复、
 *       关闭会话按 ANSWERED 结案；事务提交后经 channel-open 把工单号与状态回写外部工具</li>
 *   <li>侧栏：lookupForTool 经 channel-open 验签后返回工单上下文与关联键；订单 / 物流 / 售后摘要由 web-admin 聚合并脱敏</li>
 * </ul>
 */
@Service
class CsIntegrationService implements CsIntegrationApi, CsSidebarApi {

    private static final Logger log = LoggerFactory.getLogger(CsIntegrationService.class);

    private final CaseService cases;
    private final BuyerCaseService buyers;
    private final RequesterCaseService requester;
    private final BindingMapper bindings;
    private final SupportToolApi tools;
    private final BuyerOrderApi orders;
    private final BuyerLookupApi lookup;
    private final GuestContacts guestContacts;

    CsIntegrationService(
            CaseService cases,
            RequesterCaseService requester,
            BuyerCaseService buyers,
            BindingMapper bindings,
            SupportToolApi tools,
            BuyerOrderApi orders,
            BuyerLookupApi lookup,
            GuestContacts guestContacts) {
        this.lookup = lookup;
        this.guestContacts = guestContacts;
        this.cases = cases;
        this.requester = requester;
        this.buyers = buyers;
        this.bindings = bindings;
        this.tools = tools;
        this.orders = orders;
    }

    static String externalRequestId(String provider, String ticketId) {
        return "EXT:" + Hashes.sha256Hex(provider + ":" + ticketId).substring(0, 56);
    }

    @Override
    @Transactional
    public String onTicketEvent(ExternalTicketEvent e) {
        String provider = e.provider() == null ? "" : e.provider().trim().toUpperCase(Locale.ROOT);
        String ticketId = e.ticketId();
        if (provider.isEmpty() || ticketId == null || ticketId.isBlank()) {
            return null;
        }
        String ref = provider + ":" + ticketId + (e.messageId() == null ? "" : ":" + e.messageId());
        String caseNo = bindings.caseOf(provider, ticketId);
        CaseRow r;
        boolean created = false;
        if (caseNo == null) {
            // 乱序：关闭事件先于创建事件到达时也先建单再结案（事件已按 eventId 记为消费，不能丢）
            r = openForTicket(provider, ticketId, e);
            created = true;
        } else {
            r = cases.require(caseNo);
        }
        switch (e.eventType() == null ? "" : e.eventType()) {
            case "MESSAGE_CREATED" -> {
                if (e.fromAgent()) {
                    requester.agentRepliedExternally(r, ref);
                } else if (!created) {
                    requester.requesterReply(
                            r, null, "Customer message in support tool", actorOf(r), r.requesterId, ref, false);
                }
            }
            case "TICKET_CLOSED" -> requester.resolveExternally(r, ref);
            default -> {
                // TICKET_CREATED：建单或已绑定即可
            }
        }
        writeBackAfterCommit(provider, ticketId, r);
        return r.caseNo;
    }

    /**
     * 为外部客服工具的会话建咨询工单（按工具与会话 id 幂等）并绑定：买家优先按联系令牌识别，没有令牌时按邮箱哈希；订单号只在属于该买家时挂上。
     * 主题取工具侧会话主题（取不到时用缺省主题）。新建时未识别的请求方的联系方式加密存联系人表，时间线记一条内部的识别结果。
     */
    private CaseRow openForTicket(String provider, String ticketId, ExternalTicketEvent e) {
        BuyerToken.Claims claims = e.buyerToken() == null ? null : buyers.verifyToken(e.buyerToken());
        long buyerId = claims == null ? 0 : claims.buyerId();
        boolean byEmail = false;
        if (buyerId == 0 && e.customerEmailHash() != null) {
            // 没有买家令牌时按邮箱哈希识别买家（主流客服工具按客户邮箱关联账号；变更 iteration-4 #310）
            buyerId = lookup.buyerIdByEmailHash(e.customerEmailHash()).orElse(0L);
            byEmail = buyerId > 0;
        }
        String orderNo = null;
        String parent = null;
        long sellerId = 0;
        String candidate =
                claims != null && claims.orderNo() != null ? claims.orderNo() : CsSupport.emptyToNull(e.orderNo());
        if (buyerId > 0 && candidate != null) {
            try {
                var d = cases.ownedOrder(buyerId, candidate);
                orderNo = candidate;
                parent = d.parentOrderNo();
                sellerId = d.sellerId();
            } catch (BizException ex) {
                log.info("support ticket order not owned by token buyer: provider={} ticket={}", provider, ticketId);
            }
        }
        SupportToolApi.TicketSnapshot snap = null;
        try {
            snap = tools.fetchTicket(provider, ticketId);
        } catch (BizException ex) {
            log.warn("support tool fetchTicket failed: provider={} ticket={} code={}", provider, ticketId, ex.code());
        }
        String subject =
                snap != null && snap.subject() != null && !snap.subject().isBlank()
                        ? snap.subject()
                        : "Support conversation " + ticketId;
        CaseService.Opened o = cases.open(new CaseService.OpenSpec(
                externalRequestId(provider, ticketId),
                CaseType.INQUIRY,
                orderNo == null ? "OTHER" : "ORDER_STATUS",
                CaseChannel.CHAT,
                provider,
                ticketId,
                buyerId > 0 ? RequesterType.BUYER : RequesterType.GUEST,
                buyerId,
                orderNo,
                parent,
                null,
                sellerId,
                Priority.P3,
                "GENERAL",
                subject,
                null,
                null));
        bindings.insertIgnore(provider, ticketId, o.row().caseNo, CsSupport.ldt(cases.now()));
        if (o.created() && buyerId == 0 && e.customerEmailHash() != null) {
            // 未识别的站外请求方：联系方式加密存 cs_contact（工具侧拿得到邮箱时一并存密文；email_hash 供隐私请求与检索）
            guestContacts.save(
                    o.row().caseNo,
                    e.customerEmailHash(),
                    snap == null ? null : snap.customerEmail(),
                    snap == null ? null : snap.customerName());
        }
        if (o.created()) {
            cases.timeline(
                    o.row().caseNo,
                    null,
                    "CONVERSATION_LINKED",
                    null,
                    null,
                    "SYSTEM",
                    0,
                    buyerId == 0
                            ? "Requester not identified"
                            : byEmail ? "Buyer identified by email" : "Buyer identified by contact token",
                    provider + ":" + ticketId,
                    CaseVisibility.INTERNAL,
                    cases.now());
        }
        return o.row();
    }

    private static String actorOf(CaseRow r) {
        return RequesterType.BUYER.name().equals(r.requesterType) ? "BUYER" : "SYSTEM";
    }

    /** 回写外部工具的自定义字段（工单号、状态、订单号）：事务提交后执行，失败只记日志（下一次事件会再回写）。 */
    private void writeBackAfterCommit(String provider, String ticketId, CaseRow r) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("caseNo", r.caseNo);
        fields.put("status", r.status);
        if (r.orderNo != null && !r.orderNo.isBlank()) {
            fields.put("orderNo", r.orderNo);
        }
        Runnable call = () -> {
            try {
                tools.updateTicketFields(provider, ticketId, fields);
            } catch (RuntimeException ex) {
                log.warn(
                        "support tool write-back failed: provider={} ticket={} error={}",
                        provider,
                        ticketId,
                        ex.toString());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    call.run();
                }
            });
        } else {
            call.run();
        }
    }

    // ---------------------------------------------------------------- 侧栏

    @Override
    public SidebarContextView lookupForTool(String provider, Map<String, String> headers, byte[] body) {
        SupportToolApi.SidebarRequest req;
        try {
            req = tools.verifySidebarRequest(provider, headers, body);
        } catch (BizException e) {
            if (e.code().startsWith("CHANNEL_OPEN_")) {
                throw new BizException(CsError.CS_SIDEBAR_SIGNATURE_INVALID);
            }
            throw e;
        }
        String p = req.provider() == null
                ? provider.toUpperCase(Locale.ROOT)
                : req.provider().toUpperCase(Locale.ROOT);
        String caseNo = req.ticketId() == null ? null : bindings.caseOf(p, req.ticketId());
        if (caseNo != null) {
            return lookupByCase(caseNo);
        }
        BuyerToken.Claims claims = req.buyerToken() == null ? null : buyers.verifyToken(req.buyerToken());
        Long buyerId = claims == null ? null : claims.buyerId();
        String orderNo = null;
        String candidate =
                claims != null && claims.orderNo() != null ? claims.orderNo() : CsSupport.emptyToNull(req.orderNo());
        if (buyerId != null && candidate != null) {
            try {
                cases.ownedOrder(buyerId, candidate);
                orderNo = candidate;
            } catch (BizException ex) {
                orderNo = null;
            }
        }
        return new SidebarContextView(null, buyerId, orderNo, null, recentOrders(buyerId, orderNo), List.of());
    }

    @Override
    public SidebarContextView lookupByCase(String caseNo) {
        CaseRow r = cases.require(caseNo);
        Long buyerId = RequesterType.BUYER.name().equals(r.requesterType) && r.requesterId > 0 ? r.requesterId : null;
        String orderNo = CsSupport.emptyToNull(r.orderNo);
        List<CaseEventView> timeline = cases.timeline(caseNo, false);
        List<CaseEventView> recent = timeline.subList(Math.max(0, timeline.size() - 10), timeline.size());
        return new SidebarContextView(
                CsSupport.summary(r),
                buyerId,
                orderNo,
                CsSupport.emptyToNull(r.aftersaleNo),
                recentOrders(buyerId, orderNo),
                List.copyOf(recent));
    }

    /** 工单关联订单在前，其余为买家最近订单（最多 5 个）。 */
    private List<String> recentOrders(Long buyerId, String orderNo) {
        List<String> out = new ArrayList<>();
        if (orderNo != null) {
            out.add(orderNo);
        }
        if (buyerId == null) {
            return out;
        }
        try {
            for (BuyerOrderApi.OrderCardView c :
                    orders.list(buyerId, BuyerOrderTab.ALL, new PageQuery(1, 5)).items()) {
                if (out.size() >= 5) {
                    break;
                }
                if (!out.contains(c.orderNo())) {
                    out.add(c.orderNo());
                }
            }
        } catch (RuntimeException e) {
            log.warn("recent orders unavailable for sidebar: {}", e.toString());
        }
        return out;
    }
}
