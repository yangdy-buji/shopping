package com.yuanyuan.web.buyer.aftersale;

import com.yuanyuan.aftersale.api.AftersaleRecallApi;
import com.yuanyuan.aftersale.api.AftersaleRecallApi.ClaimRecallCommand;
import com.yuanyuan.aftersale.api.AftersaleRecallApi.RecallLineStatus;
import com.yuanyuan.aftersale.api.AftersaleRecallApi.RecallLineView;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.product.api.ProductRecallApi;
import com.yuanyuan.product.api.ProductRecallApi.RecallStatus;
import com.yuanyuan.product.api.ProductRecallApi.RecallView;
import com.yuanyuan.product.api.RecallRemedy;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 买家端召回（变更 iteration-5 #72）：公开的召回公告（/recalls、/recalls/{no}，不登录可看，no-cache），
 * 登录买家的受影响商品与领取补救（/account/recalls）。能否领取只看售后返回的 claimable（展示与执行同一判定）。
 */
final class RecallController {

    private RecallController() {}

    /** 公告（只含公开信息：不含发起人与内部 id 之外的数据）。 */
    record RecallNoticeView(
            String recallNo,
            String title,
            String hazard,
            RecallRemedy remedy,
            String cpscRef,
            String noticeUrl,
            String noticeText,
            RecallStatus status,
            List<RecallNoticeProduct> products,
            Instant openedAt,
            Instant closedAt) {
        static RecallNoticeView of(RecallView v) {
            return new RecallNoticeView(
                    v.recallNo(),
                    v.title(),
                    v.hazard(),
                    v.remedy(),
                    v.cpscRef(),
                    v.noticeUrl(),
                    v.noticeText(),
                    v.status(),
                    v.products().stream()
                            .map(p -> new RecallNoticeProduct(String.valueOf(p.productId()), p.title(), p.mainImage()))
                            .toList(),
                    v.createdAt(),
                    v.closedAt());
        }
    }

    record RecallNoticeProduct(String productId, String title, String mainImage) {}

    record RecallMyLine(
            String recallNo,
            String recallTitle,
            String orderNo,
            String itemId,
            String itemTitle,
            String remedy,
            RecallLineStatus status,
            boolean claimable,
            String claimedRemedy,
            String aftersaleNo,
            AftersaleStatus aftersaleStatus,
            String caseNo,
            Instant createdAt,
            Instant claimedAt) {
        static RecallMyLine of(RecallLineView v) {
            return new RecallMyLine(
                    v.recallNo(),
                    v.recallTitle(),
                    v.orderNo(),
                    String.valueOf(v.itemId()),
                    v.itemTitle(),
                    v.remedy(),
                    v.status(),
                    v.claimable(),
                    v.claimedRemedy(),
                    v.aftersaleNo(),
                    v.aftersaleStatus(),
                    v.caseNo(),
                    v.createdAt(),
                    v.claimedAt());
        }
    }

    /** @param choice 补救方式（须等于召回的 remedy） */
    record RecallClaimRequest(String requestId, String recallNo, String itemId, String choice) {}

    @Tag(name = "buyer-recall")
    @RestController
    @RequestMapping("/api/buyer/v1/recalls")
    @PublicEndpoint
    static class Notices {

        /** 不做公共缓存：GET 会下发 XSRF Cookie（CsrfFilter 只对 catalog / site 豁免），结束召回需即时可见。 */
        private static final CacheControl NO_CACHE = CacheControl.noCache();

        private final ProductRecallApi recalls;

        Notices(ProductRecallApi recalls) {
            this.recalls = recalls;
        }

        @Operation(summary = "召回公告列表（进行中在前）")
        @GetMapping
        ResponseEntity<List<RecallNoticeView>> list(@RequestParam(defaultValue = "20") int limit) {
            return ResponseEntity.ok()
                    .cacheControl(NO_CACHE)
                    .body(recalls.listPublicRecalls(limit).stream()
                            .map(RecallNoticeView::of)
                            .toList());
        }

        @Operation(summary = "召回公告详情")
        @GetMapping("/{recallNo}")
        ResponseEntity<RecallNoticeView> detail(@PathVariable String recallNo) {
            return ResponseEntity.ok().cacheControl(NO_CACHE).body(RecallNoticeView.of(recalls.getRecall(recallNo)));
        }
    }

    @Tag(name = "buyer-recall")
    @RestController
    @RequestMapping("/api/buyer/v1/account/recalls")
    @BuyerOnly
    static class Mine {

        private final AftersaleRecallApi aftersale;

        Mine(AftersaleRecallApi aftersale) {
            this.aftersale = aftersale;
        }

        @Operation(summary = "我受召回影响的商品（含已系统退款与已领取的）")
        @GetMapping
        List<RecallMyLine> list(@RequestParam(required = false) String recallNo, HttpServletRequest http) {
            return aftersale.listForBuyer(Auth.buyer(http).accountId(), recallNo).stream()
                    .map(RecallMyLine::of)
                    .toList();
        }

        @Operation(summary = "领取召回补救（退款免退货 / 换新 / 维修）；requestId 或 Idempotency-Key 幂等")
        @PostMapping("/claims")
        RecallMyLine claim(
                @RequestBody RecallClaimRequest req,
                @RequestHeader(value = "Idempotency-Key", required = false) String key,
                HttpServletRequest http) {
            String requestId = req.requestId() != null && !req.requestId().isBlank() ? req.requestId() : key;
            if (requestId == null || requestId.isBlank() || requestId.length() > 64) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.requestIdMax64"));
            }
            long itemId;
            try {
                itemId = Long.parseLong(req.itemId() == null ? "" : req.itemId().trim());
            } catch (NumberFormatException e) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.idIsInvalid"));
            }
            return RecallMyLine.of(aftersale.claim(new ClaimRecallCommand(
                    requestId, Auth.buyer(http).accountId(), req.recallNo(), itemId, req.choice())));
        }
    }
}
