package com.yuanyuan.cs.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CsError;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.cs.api.Ruling;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 投诉规则（设计 §3.2）：原因码与优先级、可执行动作（RULE，与工单详情 actions 共用）、裁决与处置的组合校验。
 * 一期平台坐席直接判定（二期先置 WAIT_SELLER 等商家 48 小时答复）。
 */
public final class ComplaintRules {

    /** 原因码：质量、仿冒、与描述不符、配送、服务态度、安全隐患（P1）、其他。 */
    public static final Set<String> REASONS =
            Set.of("QUALITY", "COUNTERFEIT", "NOT_AS_DESCRIBED", "DELIVERY", "SERVICE_ATTITUDE", "SAFETY", "OTHER");

    public static final int MAX_EVIDENCE = 9;
    public static final int MAX_TAKEDOWN = 20;

    private ComplaintRules() {}

    /** 安全隐患 P1（设计 §6：安全问题 1 小时响应）；仿冒 P2；其余 P3。 */
    public static Priority priority(String reason) {
        return switch (reason) {
            case "SAFETY" -> Priority.P1;
            case "COUNTERFEIT" -> Priority.P2;
            default -> Priority.P3;
        };
    }

    /** 投诉的坐席动作：未裁决且工单未结案（等待买家补充时不裁决）时可 RULE。 */
    public static List<String> actions(CaseStatus s, boolean ruled) {
        List<String> a = new ArrayList<>();
        if (!ruled && CaseTransitions.isOpen(s) && s != CaseStatus.WAIT_REQUESTER) {
            a.add("RULE");
        }
        return a;
    }

    public static void requireRule(CaseStatus s, boolean ruled) {
        if (!actions(s, ruled).contains("RULE")) {
            throw new BizException(
                    CsError.CS_CASE_STATE, MessageText.variant(CsError.CS_CASE_STATE, "actionNotAllowed", "RULE", s));
        }
    }

    /**
     * 处置组合：REJECT 不得带下架或赔付；下架最多 20 个 offer。
     *
     * @return 违反时的错误文案 key（COMMON_INVALID_ARGUMENT 变体），合法为 null
     */
    public static String invalidDispositions(Ruling ruling, int takedowns, boolean compensation, boolean penalty) {
        if (ruling == Ruling.REJECT && (takedowns > 0 || compensation || penalty)) {
            return "cs.rejectHasNoDisposition";
        }
        if (takedowns > MAX_TAKEDOWN) {
            return "cs.tooManyOffers";
        }
        return null;
    }

    /** 结案码：有赔付 COMPENSATED，否则有下架 TAKEN_DOWN，支持但无处置 ANSWERED，驳回 REJECTED。 */
    public static ResolutionCode resolution(Ruling ruling, boolean compensated, boolean takenDown) {
        if (ruling == Ruling.REJECT) {
            return ResolutionCode.REJECTED;
        }
        if (compensated) {
            return ResolutionCode.COMPENSATED;
        }
        return takenDown ? ResolutionCode.TAKEN_DOWN : ResolutionCode.ANSWERED;
    }
}
