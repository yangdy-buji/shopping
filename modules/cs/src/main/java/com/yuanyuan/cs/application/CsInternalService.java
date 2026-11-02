package com.yuanyuan.cs.application;

import com.yuanyuan.cs.api.CaseChannel;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.CompensationApi;
import com.yuanyuan.cs.api.CompensationBearer;
import com.yuanyuan.cs.api.CompensationSource;
import com.yuanyuan.cs.api.CreateCompensationCommand;
import com.yuanyuan.cs.api.CsCaseInternalApi;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.cs.api.RequesterType;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 售后同步调用（设计 §3.5）：系统转客服（openSystemCase，幂等键 sourceType:sourceNo）与裁决附带赔付（createFromArbitration，幂等键
 * AFTERSALE_ARBITRATION + 售后单号；一期不开放平台介入，接口先实现）。系统工单类型：AFTERSALE_ESCALATION（买家对售后结果有异议）为 DISPUTE_LINK，
 * 其余（节点超时转客服、退货在途超时、拦截失败、INR 核实）为 INQUIRY 子类型 AFTERSALE；都进 AFTERSALE_REVIEW 队列（变更 #132）。
 */
@Service
class CsInternalService implements CsCaseInternalApi, CompensationApi {

    static final Set<String> DISPUTE_SOURCES = Set.of("AFTERSALE_ESCALATION", "AFTERSALE_INTERVENTION");

    private final CaseService cases;
    private final CompensationService comps;

    CsInternalService(CaseService cases, CompensationService comps) {
        this.cases = cases;
        this.comps = comps;
    }

    @Override
    @Transactional
    public String openSystemCase(OpenSystemCaseCommand cmd) {
        String sourceType = CsSupport.require(cmd.sourceType(), "sourceType", 24);
        String sourceNo = CsSupport.require(cmd.sourceNo(), "sourceNo", 64);
        boolean dispute = DISPUTE_SOURCES.contains(sourceType);
        String subject = cmd.subject() == null || cmd.subject().isBlank() ? sourceType + " " + sourceNo : cmd.subject();
        CaseService.Opened o = cases.open(new CaseService.OpenSpec(
                requestId(sourceType, sourceNo),
                dispute ? CaseType.DISPUTE_LINK : CaseType.INQUIRY,
                dispute ? "" : "AFTERSALE",
                CaseChannel.SYSTEM,
                sourceType,
                sourceNo,
                cmd.buyerId() > 0 ? RequesterType.BUYER : RequesterType.GUEST,
                Math.max(0, cmd.buyerId()),
                cmd.orderNo(),
                null,
                cmd.aftersaleNo(),
                cmd.sellerId(),
                cmd.priority() == null ? (dispute ? Priority.P2 : Priority.P3) : cmd.priority(),
                "AFTERSALE_REVIEW",
                subject,
                null,
                null));
        return o.row().caseNo;
    }

    /** 幂等键 sourceType:sourceNo；超过 request_id 列宽（64）时取哈希。 */
    static String requestId(String sourceType, String sourceNo) {
        String raw = sourceType + ":" + sourceNo;
        return raw.length() <= 64
                ? raw
                : "SYS:" + com.yuanyuan.common.crypto.Hashes.sha256Hex(raw).substring(0, 56);
    }

    @Override
    @Transactional
    public String createFromArbitration(ArbitrationCompensationCommand cmd) {
        String aftersaleNo = CsSupport.require(cmd.aftersaleNo(), "aftersaleNo", 32);
        return comps.create(new CreateCompensationCommand(
                aftersaleNo,
                CompensationSource.AFTERSALE_ARBITRATION,
                aftersaleNo,
                null,
                cmd.orderNo(),
                cmd.userId(),
                cmd.sellerId(),
                CompensationBearer.PLATFORM,
                cmd.type(),
                cmd.baseAmount(),
                cmd.multiple(),
                cmd.amount(),
                cmd.payoutMethod(),
                "Aftersale arbitration " + aftersaleNo,
                cmd.operatorId()));
    }
}
