package com.yuanyuan.product.application.price;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.ChangeRequestStatus;
import com.yuanyuan.product.api.GuardrailHit;
import com.yuanyuan.product.api.PriceError;
import com.yuanyuan.product.infrastructure.price.PriceChangeRequestMapper;
import com.yuanyuan.product.infrastructure.price.PriceChangeRequestRow;
import com.yuanyuan.product.infrastructure.price.PriceStore;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/** 改价单的状态迁移（条件更新：当前状态 + version）与护栏命中项的 JSON 存取。 */
final class PriceRequests {

    private PriceRequests() {}

    static void transition(
            PriceChangeRequestMapper mapper,
            PriceChangeRequestRow r,
            ChangeRequestStatus from,
            ChangeRequestStatus to,
            Instant now,
            Long approverId,
            String reviewReason) {
        UpdateWrapper<PriceChangeRequestRow> w = new UpdateWrapper<PriceChangeRequestRow>()
                .eq("id", r.id)
                .eq("status", from.name())
                .eq("version", r.version)
                .set("status", to.name())
                .set("version", r.version + 1)
                .set("updated_at", PriceStore.utc(now));
        if (approverId != null) {
            w.set("approver_id", approverId);
        }
        if (reviewReason != null) {
            w.set("review_reason", reviewReason);
        }
        if (mapper.update(null, w) == 0) {
            throw new BizException(PriceError.PRICE_REQUEST_STATE);
        }
        r.status = to.name();
        r.version = r.version + 1;
        r.approverId = approverId == null ? r.approverId : approverId;
        r.reviewReason = reviewReason == null ? r.reviewReason : reviewReason;
    }

    static String hitsJson(List<GuardrailHit> hits) {
        return hits.stream().map(h -> "\"" + h.name() + "\"").collect(Collectors.joining(",", "[", "]"));
    }

    static List<GuardrailHit> hits(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        return Arrays.stream(json.replaceAll("[\\[\\]\"\\s]", "").split(","))
                .filter(s -> !s.isEmpty())
                .map(GuardrailHit::valueOf)
                .toList();
    }

    static String message(ChangeRequestStatus s) {
        return switch (s) {
            case APPLIED -> "Price updated.";
            case NEED_CONFIRM -> "This change hits a price guardrail. Please confirm.";
            case PENDING_APPROVAL -> "This change hits a price guardrail and is waiting for approval.";
            case REJECTED -> "The price is outside the allowed range.";
            case CANCELED -> "This change was canceled.";
        };
    }
}
