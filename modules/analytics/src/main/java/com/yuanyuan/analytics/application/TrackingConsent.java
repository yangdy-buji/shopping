package com.yuanyuan.analytics.application;

import com.yuanyuan.user.api.ConsentApi;
import com.yuanyuan.user.api.ConsentPurpose;
import com.yuanyuan.user.api.ConsentStatus;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 采集前的同意判定（评审页 B11：读用户模块现有的同意状态，不另建同意表）。第一方触点按退出制（用户决定 2026-11-17，待律师确认）：
 * 请求带 GPC，或访客 / 用户的分析用途为 DENIED、WITHDRAWN 时不记；没有记录视为未退出。第三方（PostHog 等，K2）另按先同意制。
 */
@Component
class TrackingConsent {

    private final ConsentApi consents;

    TrackingConsent(ConsentApi consents) {
        this.consents = consents;
    }

    boolean firstPartyAllowed(String anonId, Long userId, boolean gpc) {
        if (gpc) {
            return false;
        }
        if (optedOut(consents.current(ConsentApi.SUBJECT_VISITOR, anonId))) {
            return false;
        }
        return userId == null || !optedOut(consents.current(ConsentApi.SUBJECT_USER, String.valueOf(userId)));
    }

    private static boolean optedOut(Map<ConsentPurpose, ConsentStatus> state) {
        ConsentStatus s = state == null ? null : state.get(ConsentPurpose.ANALYTICS);
        return s == ConsentStatus.DENIED || s == ConsentStatus.WITHDRAWN;
    }
}
