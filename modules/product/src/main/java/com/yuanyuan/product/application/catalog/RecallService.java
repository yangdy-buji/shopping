package com.yuanyuan.product.application.catalog;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.events.product.ProductRecallOpened;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductRecallApi;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.RecallRemedy;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.application.offer.OfferShelfService;
import com.yuanyuan.product.domain.catalog.RecallRules;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.catalog.RecallCaseMapper;
import com.yuanyuan.product.infrastructure.catalog.RecallCaseRow;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

/**
 * 召回单（设计“商品 / 召回（一期最小版）”，变更 iteration-5 #64–#67）：建单、封禁（按产品：产品 BLOCKED + 全部 offer BANNED；
 * 按 offer：只封禁这些 offer）与 ProductRecallOpened 同一事务。触达与召回售后由交易、售后、通知按事件完成，本模块不写它们的数据。
 */
@Service
class RecallService implements ProductRecallApi {

    private static final TypeReference<List<Long>> IDS = new TypeReference<>() {};

    private final RecallCaseMapper recalls;
    private final ProductMapper products;
    private final OfferMapper offers;
    private final ProductLibraryService library;
    private final OfferShelfService shelf;
    private final ProductSupport support;
    private final ApplicationEventPublisher events;

    RecallService(
            RecallCaseMapper recalls,
            ProductMapper products,
            OfferMapper offers,
            ProductLibraryService library,
            OfferShelfService shelf,
            ProductSupport support,
            ApplicationEventPublisher events) {
        this.recalls = recalls;
        this.products = products;
        this.offers = offers;
        this.library = library;
        this.shelf = shelf;
        this.support = support;
        this.events = events;
    }

    @Override
    @Transactional
    public String openRecall(OpenRecallCommand cmd) {
        List<Long> productIds = RecallRules.distinctIds(cmd.productIds());
        List<Long> offerIds = RecallRules.distinctIds(cmd.offerIds());
        RecallRules.requireScope(productIds, offerIds);
        RecallRules.requireText(cmd.title(), cmd.hazard(), cmd.noticeText(), cmd.cpscRef(), cmd.noticeUrl());
        RecallRules.requireRemedy(cmd.remedy());
        long id = support.idempotent(cmd.requestId(), "recall:open", () -> create(cmd, productIds, offerIds));
        RecallCaseRow row = recalls.selectById(id);
        return row.recallNo;
    }

    private long create(OpenRecallCommand cmd, List<Long> productIds, List<Long> offerIds) {
        for (Long pid : productIds) {
            ProductRow p = library.productIncludingDeleted(pid); // PRODUCT_NOT_FOUND
            if (!ProductStatus.BLOCKED.name().equals(p.status)) {
                library.blockForRecall(pid, "RECALL:" + RecallRules.trimToNull(cmd.title()), cmd.operatorId());
            }
        }
        List<Long> toBan = new ArrayList<>();
        for (Long oid : offerIds) {
            OfferRow o = offers.selectById(oid);
            if (o == null) {
                throw new BizException(ProductError.PRODUCT_OFFER_NOT_FOUND);
            }
            if (!OfferStatus.BANNED.name().equals(o.status)) {
                toBan.add(oid);
            }
        }
        if (!toBan.isEmpty()) {
            shelf.ban(toBan, "RECALL:" + RecallRules.trimToNull(cmd.title()));
        }
        long id = support.nextId();
        LocalDateTime now = support.now();
        RecallCaseRow r = new RecallCaseRow();
        r.id = id;
        r.recallNo = RecallRules.recallNo(id);
        r.title = cmd.title().strip();
        r.productIds = support.write(productIds);
        r.offerIds = support.write(offerIds);
        r.cpscRef = RecallRules.trimToNull(cmd.cpscRef());
        r.hazard = cmd.hazard().strip();
        r.remedy = cmd.remedy().name();
        r.noticeUrl = RecallRules.trimToNull(cmd.noticeUrl());
        r.noticeText = cmd.noticeText().strip();
        r.status = RecallStatus.OPEN.name();
        r.createdBy = cmd.operatorId();
        r.version = 0;
        r.createdAt = now;
        r.updatedAt = now;
        recalls.insert(r);
        events.publishEvent(new ProductRecallOpened(
                DomainEvent.newEventId(),
                r.recallNo,
                support.instant(),
                r.recallNo,
                productIds,
                offerIds,
                r.remedy,
                r.title,
                r.noticeUrl,
                BizCoded.NONE));
        return id;
    }

    @Override
    @Transactional
    public RecallView closeRecall(String recallNo, int version, long operatorId) {
        RecallCaseRow r = require(recallNo);
        if (!RecallStatus.OPEN.name().equals(r.status)) {
            throw new BizException(ProductError.PRODUCT_ILLEGAL_STATE);
        }
        LocalDateTime now = support.now();
        int n = recalls.update(
                null,
                new UpdateWrapper<RecallCaseRow>()
                        .eq("id", r.id)
                        .eq("status", RecallStatus.OPEN.name())
                        .eq("version", version)
                        .set("status", RecallStatus.CLOSED.name())
                        .set("closed_by", operatorId)
                        .set("closed_at", now)
                        .set("version", version + 1)
                        .set("updated_at", now));
        if (n == 0) {
            throw new BizException(ProductError.PRODUCT_VERSION_CONFLICT);
        }
        return view(require(recallNo));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<RecallView> listRecalls(RecallStatus status, PageQuery page) {
        QueryWrapper<RecallCaseRow> q =
                new QueryWrapper<RecallCaseRow>().eq(status != null, "status", status == null ? null : status.name());
        long total = recalls.selectCount(q);
        List<RecallCaseRow> rows = recalls.selectList(
                q.orderByDesc("created_at", "id").last("LIMIT " + page.size() + " OFFSET " + page.offset()));
        return PageResult.of(views(rows), total, page);
    }

    @Override
    @Transactional(readOnly = true)
    public RecallView getRecall(String recallNo) {
        return view(require(recallNo));
    }

    @Override
    @Transactional(readOnly = true)
    public List<RecallView> listPublicRecalls(int limit) {
        int n = Math.max(1, Math.min(limit, 50));
        // OPEN 在前（字母序 OPEN > CLOSED，按 status 降序）
        List<RecallCaseRow> rows = recalls.selectList(new QueryWrapper<RecallCaseRow>()
                .orderByDesc("status")
                .orderByDesc("created_at", "id")
                .last("LIMIT " + n));
        return views(rows);
    }

    private RecallCaseRow require(String recallNo) {
        RecallCaseRow r = recallNo == null
                ? null
                : recalls.selectOne(new QueryWrapper<RecallCaseRow>().eq("recall_no", recallNo));
        if (r == null) {
            throw new BizException(ProductError.PRODUCT_RECALL_NOT_FOUND);
        }
        return r;
    }

    private RecallView view(RecallCaseRow r) {
        return views(List.of(r)).getFirst();
    }

    /** 批量组装：涉及的产品（按 offer 召回时取 offer 所属产品）一次查回。 */
    private List<RecallView> views(List<RecallCaseRow> rows) {
        Map<Long, List<Long>> productsOf = new java.util.HashMap<>();
        Set<Long> offerIds = new LinkedHashSet<>();
        for (RecallCaseRow r : rows) {
            offerIds.addAll(support.readList(r.offerIds, IDS));
        }
        Map<Long, Long> offerProduct = offerIds.isEmpty()
                ? Map.of()
                : offers.selectByIds(offerIds).stream()
                        .filter(o -> o.productId != null)
                        .collect(Collectors.toMap(o -> o.id, o -> o.productId, (a, b) -> a));
        Set<Long> productIds = new LinkedHashSet<>();
        for (RecallCaseRow r : rows) {
            Set<Long> ps = new LinkedHashSet<>(support.readList(r.productIds, IDS));
            support.readList(r.offerIds, IDS).stream()
                    .map(offerProduct::get)
                    .filter(Objects::nonNull)
                    .forEach(ps::add);
            productsOf.put(r.id, List.copyOf(ps));
            productIds.addAll(ps);
        }
        Map<Long, ProductRow> byId = productIds.isEmpty()
                ? Map.of()
                : products.selectByIds(productIds).stream().collect(Collectors.toMap(p -> p.id, Function.identity()));
        List<RecallView> out = new ArrayList<>();
        for (RecallCaseRow r : rows) {
            List<RecallProduct> ps = productsOf.get(r.id).stream()
                    .map(byId::get)
                    .filter(Objects::nonNull)
                    .map(p -> new RecallProduct(p.id, p.title, p.mainImage))
                    .toList();
            out.add(new RecallView(
                    r.recallNo,
                    r.title,
                    support.readList(r.productIds, IDS),
                    support.readList(r.offerIds, IDS),
                    r.cpscRef,
                    r.hazard,
                    RecallRemedy.valueOf(r.remedy),
                    r.noticeUrl,
                    r.noticeText,
                    RecallStatus.valueOf(r.status),
                    ps,
                    r.createdBy,
                    ProductSupport.instant(r.createdAt),
                    r.closedAt == null ? null : ProductSupport.instant(r.closedAt),
                    r.version));
        }
        return out;
    }
}
