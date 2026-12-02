package com.yuanyuan.product.application;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.events.product.ProductChangeType;
import com.yuanyuan.events.product.ProductChanged;
import com.yuanyuan.events.product.ProductSubmissionReviewed;
import com.yuanyuan.product.infrastructure.catalog.CatalogSqlMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.function.LongSupplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 商品模块应用层共用：JSON 列转换、时间（UTC 存储、业务日 America/Los_Angeles）、雪花 id、
 * 写接口幂等（product_request_log，与业务同事务）、事件发布（ApplicationEventPublisher，事件发布登记与业务同事务落库）。
 */
@Component
public class ProductSupport {

    private static final TypeReference<List<DeliveryBy>> DELIVERY_MODES = new TypeReference<>() {};

    public static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    private final JsonMapper json;
    private final Clock clock;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final CatalogSqlMapper sql;

    public ProductSupport(
            JsonMapper json, Clock clock, IdGenerator ids, ApplicationEventPublisher events, CatalogSqlMapper sql) {
        this.json = json;
        this.clock = clock;
        this.ids = ids;
        this.events = events;
        this.sql = sql;
    }

    public long nextId() {
        return ids.nextId();
    }

    public Instant instant() {
        return clock.instant();
    }

    public LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    public LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE);
    }

    public static Instant instant(LocalDateTime utc) {
        return utc == null ? null : utc.toInstant(ZoneOffset.UTC);
    }

    public String write(Object value) {
        return value == null ? null : json.writeValueAsString(value);
    }

    public <T> T read(String text, Class<T> type) {
        return text == null || text.isBlank() ? null : json.readValue(text, type);
    }

    public <T> T read(String text, TypeReference<T> type) {
        return text == null || text.isBlank() ? null : json.readValue(text, type);
    }

    /** offer.delivery_modes（JSON 数组，按枚举 name 存）；列为空返回 null。 */
    public List<DeliveryBy> readDeliveryModes(String text) {
        return text == null ? null : readList(text, DELIVERY_MODES);
    }

    public <T> List<T> readList(String text, TypeReference<List<T>> type) {
        List<T> v = read(text, type);
        return v == null ? List.of() : v;
    }

    /**
     * 写接口幂等：同一 requestId 已处理过则返回首次结果 id，否则执行 action 并登记（同一事务，唯一键兜底并发重复）。
     * requestId 为空时直接执行。
     */
    public long idempotent(String requestId, String operation, LongSupplier action) {
        if (requestId == null || requestId.isBlank()) {
            return action.getAsLong();
        }
        if (requestId.length() > 64) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.requestIdTooLong"));
        }
        Long done = sql.requestResult(requestId, operation);
        if (done != null) {
            return done;
        }
        long id = action.getAsLong();
        try {
            sql.logRequest(requestId, operation, id, now());
        } catch (DuplicateKeyException e) {
            throw new BizException(CommonError.COMMON_IDEMPOTENCY_IN_PROGRESS);
        }
        return id;
    }

    public void productChanged(long productId, long familyId, ProductChangeType type, int version) {
        events.publishEvent(new ProductChanged(
                DomainEvent.newEventId(),
                String.valueOf(productId),
                instant(),
                productId,
                familyId,
                type,
                version,
                null,
                BizCoded.NONE));
    }

    /** 产品封禁；blockSource 见 {@link ProductChanged#blockSource()}。 */
    public void productBlocked(long productId, long familyId, int version, String blockSource) {
        events.publishEvent(new ProductChanged(
                DomainEvent.newEventId(),
                String.valueOf(productId),
                instant(),
                productId,
                familyId,
                ProductChangeType.BLOCKED,
                version,
                blockSource,
                BizCoded.NONE));
    }

    public void offerChanged(
            long offerId,
            Long productId,
            long sellerId,
            OfferChangeType type,
            String productType,
            FulfillmentType fulfillmentType,
            boolean giftOnly,
            Set<String> changedFields,
            int version) {
        events.publishEvent(new OfferChanged(
                DomainEvent.newEventId(),
                String.valueOf(offerId),
                instant(),
                offerId,
                productId,
                sellerId,
                type,
                productType,
                fulfillmentType,
                giftOnly,
                changedFields == null ? Set.of() : Set.copyOf(changedFields),
                version,
                BizCoded.NONE));
    }

    public void submissionReviewed(
            long submissionId, long sellerId, boolean approved, Long productId, Long listingTaskId) {
        events.publishEvent(new ProductSubmissionReviewed(
                DomainEvent.newEventId(),
                String.valueOf(submissionId),
                instant(),
                submissionId,
                sellerId,
                approved,
                productId,
                listingTaskId,
                BizCoded.NONE));
    }

    public static BizException notFound(com.yuanyuan.common.ErrorCode code) {
        return new BizException(code);
    }

    /** 条件不满足时抛 COMMON_INVALID_ARGUMENT；文案用资源 key，变体带模块名（COMMON_INVALID_ARGUMENT.product.*）。 */
    public static void require(boolean condition, MessageText message) {
        if (!condition) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, message);
        }
    }

    public static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
