package com.yuanyuan.product.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;

/**
 * 召回（一期最小版；设计“商品 / 召回”，CatalogAdminApi.openRecall 拆为独立接口，变更 iteration-5 #64）。
 * 运营发起召回单：按产品召回时产品 BLOCKED、全部 offer 封禁；按 offer 召回时只封禁指定 offer。同一事务发 ProductRecallOpened，
 * 交易据此查已付款订单行并触达买家、开放召回类售后。买家端的公告读接口公开。
 */
public interface ProductRecallApi {

    /**
     * 发起召回；requestId 幂等（product_request_log）。productIds 与 offerIds 至少一个；已 BLOCKED 的产品不再封禁（不报错），
     * 已封禁的 offer 跳过。
     *
     * @return recallNo
     * @throws com.yuanyuan.common.BizException PRODUCT_NOT_FOUND / PRODUCT_OFFER_NOT_FOUND / COMMON_INVALID_ARGUMENT
     */
    String openRecall(OpenRecallCommand cmd);

    /** 结束召回（OPEN → CLOSED；公告页标注已结束；已开放的召回售后资格不收回）。version 条件更新。 */
    RecallView closeRecall(String recallNo, int version, long operatorId);

    PageResult<RecallView> listRecalls(RecallStatus status, PageQuery page);

    /** @throws com.yuanyuan.common.BizException PRODUCT_RECALL_NOT_FOUND */
    RecallView getRecall(String recallNo);

    /** 买家端公告列表：OPEN 在前，再按发起时间倒序，limit ≤ 50。 */
    List<RecallView> listPublicRecalls(int limit);

    enum RecallStatus {
        OPEN,
        CLOSED
    }

    /**
     * @param title 公告标题（英文，买家可见），≤ 200
     * @param hazard 危害说明，≤ 512
     * @param cpscRef CPSC 召回编号，可空
     * @param noticeUrl 外部公告链接（http / https），可空
     * @param noticeText 公告正文（纯文本，买家可见），≤ 5000
     */
    record OpenRecallCommand(
            String requestId,
            List<Long> productIds,
            List<Long> offerIds,
            String title,
            String hazard,
            RecallRemedy remedy,
            String cpscRef,
            String noticeUrl,
            String noticeText,
            long operatorId) {}

    /** @param products 召回涉及的产品（含按 offer 召回时 offer 所属产品）的标题与主图，供公告页展示 */
    record RecallView(
            String recallNo,
            String title,
            List<Long> productIds,
            List<Long> offerIds,
            String cpscRef,
            String hazard,
            RecallRemedy remedy,
            String noticeUrl,
            String noticeText,
            RecallStatus status,
            List<RecallProduct> products,
            long createdBy,
            Instant createdAt,
            Instant closedAt,
            int version) {}

    record RecallProduct(long productId, String title, String mainImage) {}
}
