package com.yuanyuan.product.application.listing;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.ComplianceRulesApi;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.application.offer.OfferShelfService;
import com.yuanyuan.product.domain.listing.ComplianceInspection;
import com.yuanyuan.product.domain.listing.RuleBook;
import com.yuanyuan.product.infrastructure.catalog.CatalogSqlMapper;
import com.yuanyuan.product.infrastructure.catalog.CategoryMapper;
import com.yuanyuan.product.infrastructure.catalog.CategoryRow;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jsoup.Jsoup;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link ComplianceRulesApi} 实现（管理后台 #5，变更 iteration-5 #368–#373）。状态变更按当前状态 + version 条件更新。
 * 巡检只开案件不自动处置；同一 offer 同一组命中只开一次（uk_offer_hash），已被下架 / 驳回的再次上架且命中不变时重开。
 */
@Service
class ComplianceRulesService implements ComplianceRulesApi {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<List<InspectionHit>> HITS = new TypeReference<>() {};
    private static final String OPEN = "OPEN";
    private static final int SCAN_PAGE = 200;

    private final JdbcClient jdbc;
    private final ComplianceRuleBook book;
    private final OfferMapper offers;
    private final ProductMapper products;
    private final CategoryMapper categories;
    private final CatalogSqlMapper sql;
    private final OfferShelfService shelf;
    private final ProductSupport support;
    private final TransactionTemplate tx;

    ComplianceRulesService(
            JdbcClient jdbc,
            ComplianceRuleBook book,
            OfferMapper offers,
            ProductMapper products,
            CategoryMapper categories,
            CatalogSqlMapper sql,
            OfferShelfService shelf,
            ProductSupport support,
            PlatformTransactionManager txm) {
        this.jdbc = jdbc;
        this.book = book;
        this.offers = offers;
        this.products = products;
        this.categories = categories;
        this.sql = sql;
        this.shelf = shelf;
        this.support = support;
        this.tx = new TransactionTemplate(txm);
    }

    // ---------------------------------------------------------------- 规则版本

    @Override
    @Transactional(readOnly = true)
    public List<RuleSetView> listRuleSets() {
        return jdbc.sql("SELECT * FROM compliance_rule_set ORDER BY rule_version DESC LIMIT 50")
                .query(this::ruleSet)
                .list();
    }

    @Override
    @Transactional(readOnly = true)
    public RuleSetView getRuleSet(long id) {
        return requireSet(id);
    }

    @Override
    @Transactional
    public long createDraft(RuleSetContent content, String note, long operatorId) {
        RuleSetContent c = content;
        if (c == null) {
            c = jdbc.sql(
                            "SELECT * FROM compliance_rule_set WHERE status = 'PUBLISHED' ORDER BY rule_version DESC LIMIT 1")
                    .query(this::ruleSet)
                    .optional()
                    .map(RuleSetView::content)
                    .orElseGet(com.yuanyuan.product.domain.listing.ContentRules::builtinContent);
        }
        validate(c);
        long id = support.nextId();
        LocalDateTime now = support.now();
        int next = jdbc.sql("SELECT COALESCE(MAX(rule_version), 0) + 1 FROM compliance_rule_set")
                .query(Integer.class)
                .single();
        try {
            jdbc.sql(
                            "INSERT INTO compliance_rule_set (id, rule_version, status, content, note, created_by, version, created_at, updated_at)"
                                    + " VALUES (:id, :rv, 'DRAFT', :content, :note, :by, 0, :now, :now)")
                    .param("id", id)
                    .param("rv", next)
                    .param("content", JSON.writeValueAsString(c))
                    .param("note", note)
                    .param("by", operatorId)
                    .param("now", now)
                    .update();
        } catch (DuplicateKeyException e) {
            throw new BizException(ProductError.PRODUCT_VERSION_CONFLICT);
        }
        return id;
    }

    @Override
    @Transactional
    public void updateDraft(long id, RuleSetContent content, String note, int expectedVersion, long operatorId) {
        validate(content);
        requireSet(id);
        int n = jdbc.sql(
                        "UPDATE compliance_rule_set SET content = :content, note = :note, created_by = :by,"
                                + " version = version + 1, updated_at = :now WHERE id = :id AND status = 'DRAFT' AND version = :v")
                .param("content", JSON.writeValueAsString(content))
                .param("note", note)
                .param("by", operatorId)
                .param("now", support.now())
                .param("id", id)
                .param("v", expectedVersion)
                .update();
        conflictIfZero(n);
    }

    @Override
    @Transactional
    public void submit(long id, int expectedVersion, long operatorId) {
        requireSet(id);
        int n = jdbc.sql(
                        "UPDATE compliance_rule_set SET status = 'PENDING_REVIEW', submitted_by = :by,"
                                + " version = version + 1, updated_at = :now WHERE id = :id AND status = 'DRAFT' AND version = :v")
                .param("by", operatorId)
                .param("now", support.now())
                .param("id", id)
                .param("v", expectedVersion)
                .update();
        conflictIfZero(n);
    }

    @Override
    @Transactional
    public void approve(long id, int expectedVersion, long operatorId) {
        RuleSetView r = requireSet(id);
        // 编辑过内容的人和提交的人都不能复核（否则甲改、乙提交、甲通过就绕过了双人复核）
        if (Objects.equals(r.submittedBy(), operatorId) || r.createdBy() == operatorId) {
            throw new BizException(ProductError.PRODUCT_RULESET_SAME_REVIEWER);
        }
        LocalDateTime now = support.now();
        int n = jdbc.sql(
                        "UPDATE compliance_rule_set SET status = 'PUBLISHED', reviewed_by = :by, published_at = :now,"
                                + " version = version + 1, updated_at = :now WHERE id = :id AND status = 'PENDING_REVIEW' AND version = :v")
                .param("by", operatorId)
                .param("now", now)
                .param("id", id)
                .param("v", expectedVersion)
                .update();
        conflictIfZero(n);
        jdbc.sql("UPDATE compliance_rule_set SET status = 'SUPERSEDED', version = version + 1, updated_at = :now"
                        + " WHERE status = 'PUBLISHED' AND id <> :id")
                .param("now", now)
                .param("id", id)
                .update();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    book.invalidate();
                }
            });
        }
    }

    @Override
    @Transactional
    public void reject(long id, int expectedVersion, String note, long operatorId) {
        requireSet(id);
        int n = jdbc.sql(
                        "UPDATE compliance_rule_set SET status = 'REJECTED', reviewed_by = :by, note = :note,"
                                + " version = version + 1, updated_at = :now WHERE id = :id AND status = 'PENDING_REVIEW' AND version = :v")
                .param("by", operatorId)
                .param("note", note)
                .param("now", support.now())
                .param("id", id)
                .param("v", expectedVersion)
                .update();
        conflictIfZero(n);
    }

    private void validate(RuleSetContent c) {
        try {
            RuleBook.of(c);
        } catch (RuleBook.InvalidRules e) {
            String variant = e.variant();
            MessageText text = switch (variant) {
                case "empty" -> MessageText.of("PRODUCT_RULESET_INVALID.empty");
                case "code" -> MessageText.of("PRODUCT_RULESET_INVALID.code");
                case "kind" -> MessageText.of("PRODUCT_RULESET_INVALID.kind");
                case "patternMatchesEmpty" -> MessageText.of("PRODUCT_RULESET_INVALID.patternMatchesEmpty");
                case "warningFlags" -> MessageText.of("PRODUCT_RULESET_INVALID.warningFlags");
                case "shipDefault" -> MessageText.of("PRODUCT_RULESET_INVALID.shipDefault");
                default -> MessageText.of("PRODUCT_RULESET_INVALID.pattern");
            };
            throw new BizException(ProductError.PRODUCT_RULESET_INVALID, text);
        }
    }

    private RuleSetView requireSet(long id) {
        return jdbc.sql("SELECT * FROM compliance_rule_set WHERE id = :id")
                .param("id", id)
                .query(this::ruleSet)
                .optional()
                .orElseThrow(() -> new BizException(ProductError.PRODUCT_RULESET_NOT_FOUND));
    }

    private void conflictIfZero(int n) {
        if (n == 0) {
            throw new BizException(ProductError.PRODUCT_RULESET_ILLEGAL_STATE);
        }
    }

    private RuleSetView ruleSet(ResultSet rs, int i) throws SQLException {
        return new RuleSetView(
                rs.getLong("id"),
                rs.getInt("rule_version"),
                rs.getString("status"),
                JSON.readValue(rs.getString("content"), RuleSetContent.class),
                rs.getString("note"),
                rs.getLong("created_by"),
                nullableLong(rs, "submitted_by"),
                nullableLong(rs, "reviewed_by"),
                instant(rs.getTimestamp("published_at")),
                rs.getInt("version"),
                instant(rs.getTimestamp("created_at")));
    }

    // ---------------------------------------------------------------- 巡检

    @Override
    public int scan() {
        RuleBook rules = book.current();
        int ruleVersion = book.currentVersion();
        Map<Long, String> paths = categories.selectList(null).stream()
                .collect(Collectors.toMap(c -> c.id, c -> c.path == null ? "" : c.path));
        Map<Long, CategoryRow> categoryById =
                categories.selectList(null).stream().collect(Collectors.toMap(c -> c.id, Function.identity()));
        long lastId = 0;
        int opened = 0;
        while (true) {
            List<OfferRow> page =
                    offers.selectList(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<OfferRow>()
                            .eq("status", OfferStatus.ON_SHELF.name())
                            .gt("id", lastId)
                            .orderByAsc("id")
                            .last("LIMIT " + SCAN_PAGE));
            for (OfferRow o : page) {
                lastId = o.id;
                opened += inspect(o, rules, ruleVersion, paths, categoryById) ? 1 : 0;
            }
            if (page.size() < SCAN_PAGE) {
                return opened;
            }
        }
    }

    private boolean inspect(
            OfferRow o, RuleBook rules, int ruleVersion, Map<Long, String> paths, Map<Long, CategoryRow> categoryById) {
        if (o.productId == null) {
            return false;
        }
        ProductRow p = products.selectById(o.productId);
        if (p == null) {
            return false;
        }
        List<InspectionHit> hits = hitsOf(o, p, rules, paths, categoryById);
        return Boolean.TRUE.equals(tx.execute(st -> record(o, p, hits, ruleVersion)));
    }

    /**
     * 事件增量（变更 iteration-5 #490，取代 #372 的“只有每日全量”）：只巡检这些仍在售的 offer，判定与全量相同，返回新开或重开的案件数。
     * 每日全量保留：规则库发布后已上架的商品靠它（或后台“立即巡检”）。
     */
    int scanOffers(List<OfferRow> rows) {
        RuleBook rules = book.current();
        int ruleVersion = book.currentVersion();
        Map<Long, CategoryRow> categoryById =
                categories.selectList(null).stream().collect(Collectors.toMap(c -> c.id, Function.identity()));
        Map<Long, String> paths =
                categoryById.values().stream().collect(Collectors.toMap(c -> c.id, c -> c.path == null ? "" : c.path));
        int opened = 0;
        for (OfferRow o : rows) {
            if (OfferStatus.ON_SHELF.name().equals(o.status)) {
                opened += inspect(o, rules, ruleVersion, paths, categoryById) ? 1 : 0;
            }
        }
        return opened;
    }

    int scanOffer(long offerId) {
        OfferRow o = offers.selectById(offerId);
        return o == null ? 0 : scanOffers(List.of(o));
    }

    int scanProduct(long productId) {
        return scanOffers(offers.selectList(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<OfferRow>()
                .eq("product_id", productId)
                .eq("status", OfferStatus.ON_SHELF.name())));
    }

    private List<InspectionHit> hitsOf(
            OfferRow o, ProductRow p, RuleBook rules, Map<Long, String> paths, Map<Long, CategoryRow> categoryById) {
        List<ComplianceInspection.Field> fields = new ArrayList<>();
        fields.add(new ComplianceInspection.Field("Title", p.title));
        List<String> bullets = support.read(p.bulletPoints, new TypeReference<List<String>>() {});
        fields.add(new ComplianceInspection.Field("Key Features", bullets == null ? "" : String.join("\n", bullets)));
        String detail = sql.detailOf(p.id);
        fields.add(new ComplianceInspection.Field(
                "Description", detail == null ? "" : Jsoup.parse(detail).wholeText()));
        Set<String> required = new HashSet<>(rules.requiredFlags(paths.get(p.categoryId)));
        CategoryRow c = categoryById.get(p.categoryId);
        if (c != null) {
            List<String> own = support.read(c.complianceFlags, new TypeReference<List<String>>() {});
            if (own != null) {
                required.addAll(own);
            }
        }
        List<InspectionHit> hits =
                ComplianceInspection.inspect(rules, fields, required, support.read(p.compliance, Compliance.class));
        Set<String> white = jdbc.sql("SELECT rule_code, matched FROM compliance_whitelist WHERE offer_id = :id")
                .param("id", o.id)
                .query((rs, i) -> rs.getString("rule_code") + "\n" + rs.getString("matched"))
                .set();
        return hits.stream()
                .filter(h -> !white.contains(h.ruleCode() + "\n" + h.matched()))
                .toList();
    }

    /** 写案件：无命中清掉未处理案件；命中变化开新案并清旧案；命中相同且曾被处置（说明又上架了）重开。 */
    private boolean record(OfferRow o, ProductRow p, List<InspectionHit> hits, int ruleVersion) {
        LocalDateTime now = support.now();
        String hash = hits.isEmpty() ? "" : ComplianceInspection.hash(hits);
        jdbc.sql(
                        "UPDATE compliance_inspection_case SET status = 'CLEARED', handled_at = :now, version = version + 1, updated_at = :now"
                                + " WHERE offer_id = :offer AND status = 'OPEN' AND hit_hash <> :hash")
                .param("now", now)
                .param("offer", o.id)
                .param("hash", hash)
                .update();
        if (hits.isEmpty()) {
            return false;
        }
        var existing = jdbc.sql(
                        "SELECT status FROM compliance_inspection_case WHERE offer_id = :offer AND hit_hash = :hash")
                .param("offer", o.id)
                .param("hash", hash)
                .query(String.class)
                .optional();
        if (existing.isPresent()) {
            if (OPEN.equals(existing.get()) || "WHITELISTED".equals(existing.get())) {
                return false;
            }
            return jdbc.sql(
                                    "UPDATE compliance_inspection_case SET status = 'OPEN', rule_version = :rv, handled_by = NULL, handled_at = NULL,"
                                            + " version = version + 1, updated_at = :now WHERE offer_id = :offer AND hit_hash = :hash")
                            .param("rv", ruleVersion)
                            .param("now", now)
                            .param("offer", o.id)
                            .param("hash", hash)
                            .update()
                    > 0;
        }
        jdbc.sql(
                        "INSERT IGNORE INTO compliance_inspection_case (id, offer_id, product_id, title, rule_version, hits, hit_hash, status, version, created_at, updated_at)"
                                + " VALUES (:id, :offer, :product, :title, :rv, :hits, :hash, 'OPEN', 0, :now, :now)")
                .param("id", support.nextId())
                .param("offer", o.id)
                .param("product", p.id)
                .param("title", p.title == null ? "" : p.title.substring(0, Math.min(p.title.length(), 255)))
                .param("rv", ruleVersion)
                .param("hits", JSON.writeValueAsString(hits))
                .param("hash", hash)
                .param("now", now)
                .update();
        return true;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<InspectionCaseView> listCases(String status, PageQuery page) {
        boolean all = status == null || status.isBlank();
        String where = all ? "" : " WHERE status = :status";
        var count = jdbc.sql("SELECT COUNT(*) FROM compliance_inspection_case" + where);
        var select = jdbc.sql("SELECT * FROM compliance_inspection_case" + where
                + " ORDER BY updated_at DESC, id DESC LIMIT " + page.size() + " OFFSET " + page.offset());
        if (!all) {
            count = count.param("status", status);
            select = select.param("status", status);
        }
        return PageResult.of(
                select.query(this::inspectionCase).list(),
                count.query(Long.class).single(),
                page);
    }

    @Override
    @Transactional
    public void delistCase(long caseId, int expectedVersion, String note, long operatorId) {
        InspectionCaseView c = requireOpen(caseId, expectedVersion);
        OfferRow o = offers.selectById(c.offerId());
        if (o != null && OfferStatus.ON_SHELF.name().equals(o.status)) {
            shelf.offShelf(o.sellerId, List.of(o.id), note);
        }
        close(caseId, expectedVersion, "DELISTED", note, operatorId);
    }

    @Override
    @Transactional
    public void rejectCase(long caseId, int expectedVersion, String note, long operatorId) {
        InspectionCaseView c = requireOpen(caseId, expectedVersion);
        OfferRow o = offers.selectById(c.offerId());
        if (o != null) {
            shelf.rejectForCompliance(o, note);
        }
        close(caseId, expectedVersion, "REJECTED", note, operatorId);
    }

    @Override
    @Transactional
    public void whitelistCase(long caseId, int expectedVersion, String note, long operatorId) {
        InspectionCaseView c = requireOpen(caseId, expectedVersion);
        LocalDateTime now = support.now();
        for (InspectionHit h : c.hits()) {
            jdbc.sql(
                            "INSERT IGNORE INTO compliance_whitelist (id, offer_id, rule_code, matched, reason, created_by, created_at)"
                                    + " VALUES (:id, :offer, :rule, :matched, :reason, :by, :now)")
                    .param("id", support.nextId())
                    .param("offer", c.offerId())
                    .param("rule", h.ruleCode())
                    .param(
                            "matched",
                            h.matched().substring(0, Math.min(h.matched().length(), 191)))
                    .param("reason", note)
                    .param("by", operatorId)
                    .param("now", now)
                    .update();
        }
        close(caseId, expectedVersion, "WHITELISTED", note, operatorId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<WhitelistView> listWhitelist(long offerId) {
        return jdbc.sql("SELECT * FROM compliance_whitelist WHERE offer_id = :id ORDER BY created_at DESC")
                .param("id", offerId)
                .query((rs, i) -> new WhitelistView(
                        rs.getLong("offer_id"),
                        rs.getString("rule_code"),
                        rs.getString("matched"),
                        rs.getString("reason"),
                        rs.getLong("created_by"),
                        instant(rs.getTimestamp("created_at"))))
                .list();
    }

    private InspectionCaseView requireOpen(long caseId, int expectedVersion) {
        InspectionCaseView c = jdbc.sql("SELECT * FROM compliance_inspection_case WHERE id = :id")
                .param("id", caseId)
                .query(this::inspectionCase)
                .optional()
                .orElseThrow(() -> new BizException(ProductError.PRODUCT_INSPECTION_NOT_FOUND));
        if (!OPEN.equals(c.status()) || c.version() != expectedVersion) {
            throw new BizException(ProductError.PRODUCT_INSPECTION_ILLEGAL_STATE);
        }
        return c;
    }

    private void close(long caseId, int expectedVersion, String status, String note, long operatorId) {
        LocalDateTime now = support.now();
        int n = jdbc.sql(
                        "UPDATE compliance_inspection_case SET status = :status, note = :note, handled_by = :by, handled_at = :now,"
                                + " version = version + 1, updated_at = :now WHERE id = :id AND status = 'OPEN' AND version = :v")
                .param("status", status)
                .param("note", note)
                .param("by", operatorId)
                .param("now", now)
                .param("id", caseId)
                .param("v", expectedVersion)
                .update();
        if (n == 0) {
            throw new BizException(ProductError.PRODUCT_INSPECTION_ILLEGAL_STATE);
        }
    }

    private InspectionCaseView inspectionCase(ResultSet rs, int i) throws SQLException {
        return new InspectionCaseView(
                rs.getLong("id"),
                rs.getLong("offer_id"),
                rs.getLong("product_id"),
                rs.getString("title"),
                rs.getInt("rule_version"),
                JSON.readValue(rs.getString("hits"), HITS),
                rs.getString("status"),
                rs.getString("note"),
                nullableLong(rs, "handled_by"),
                instant(rs.getTimestamp("handled_at")),
                rs.getInt("version"),
                instant(rs.getTimestamp("created_at")));
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long v = rs.getLong(column);
        return rs.wasNull() ? null : v;
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toLocalDateTime().toInstant(ZoneOffset.UTC);
    }
}
