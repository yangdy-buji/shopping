package com.yuanyuan.growth.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.growth.api.GroupSaleAdminApi;
import com.yuanyuan.growth.api.GroupSaleApi;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.infrastructure.GroupSaleRepository;
import com.yuanyuan.growth.infrastructure.GroupSaleRepository.ChannelRow;
import com.yuanyuan.growth.infrastructure.GroupSaleRepository.LineRow;
import com.yuanyuan.growth.infrastructure.GroupSaleRepository.RecordRow;
import com.yuanyuan.growth.infrastructure.GroupSaleRepository.SaleRow;
import com.yuanyuan.growth.infrastructure.GroupSaleRepository.StatRow;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 微信群“群选”（cn-#168）。不受引流总开关 growth.enabled 控制（那是社媒帖子的开关）。
 *
 * <p>价格、在售与库存每次现查（{@link ProductFacts}），库里只存商品 id。截止时间读时判定，没有定时任务。
 */
@Service
class GroupSaleService implements GroupSaleApi, GroupSaleAdminApi {

    static final String DRAFT = "DRAFT";
    static final String PUBLISHED = "PUBLISHED";
    static final String ENDED = "ENDED";

    private static final List<String> ALL_MODES = List.of(EXPRESS, PICKUP, INSTANT);
    /** 新建时没传配送方式；即时配送要卖家自己勾（cn-#170）。 */
    private static final List<String> DEFAULT_MODES = List.of(EXPRESS, PICKUP);

    private static final int LIST_LIMIT = 200;
    private static final int MAX_RECORDS = 50;
    private static final int MAX_MORE_SALES = 10;
    private static final int MAX_MORE_ITEMS = 12;
    /** 去掉容易看错的 0、o、1、l、i。 */
    private static final String CODE_CHARS = "abcdefghjkmnpqrstuvwxyz23456789";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final GroupSaleRepository repo;
    private final ProductFacts facts;
    private final ObjectProvider<ObjectStorage> storage;
    private final IdGenerator ids;
    private final Clock clock;

    GroupSaleService(
            GroupSaleRepository repo,
            ProductFacts facts,
            ObjectProvider<ObjectStorage> storage,
            IdGenerator ids,
            Clock clock) {
        this.repo = repo;
        this.facts = facts;
        this.storage = storage;
        this.ids = ids;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 买家侧

    @Override
    public GroupSalePage page(String code) {
        ChannelRow c = channel(code);
        SaleRow s = saleOf(c);
        boolean open = PUBLISHED.equals(status(s));
        List<GroupSaleItem> items = new ArrayList<>(items(GrowthJson.longs(s.productIdsJson())));
        if (open) {
            items.addAll(fromOtherSales(c, s));
        }
        return new GroupSalePage(
                code, s.title(), PostViews.instant(s.endsAt()), open, s.cardImageUrl(), List.copyOf(items), modes(s));
    }

    /** 同一个群（按群名）里其他没截止的群选商品，只要有货的；配送方式比这期少的不带，免得一起下单时选不了。 */
    private List<GroupSaleItem> fromOtherSales(ChannelRow c, SaleRow s) {
        List<Long> own = GrowthJson.longs(s.productIdsJson());
        List<Long> more = repo.otherOpenSales(c.name(), s.id(), now(), MAX_MORE_SALES).stream()
                .filter(o -> modes(o).containsAll(modes(s)))
                .flatMap(o -> GrowthJson.longs(o.productIdsJson()).stream())
                .distinct()
                .filter(id -> !own.contains(id))
                .limit(MAX_MORE_ITEMS)
                .toList();
        return more.isEmpty()
                ? List.of()
                : items(more).stream().filter(GroupSaleItem::available).toList();
    }

    @Override
    public void requireDeliveryMode(String code, String mode) {
        List<String> allowed = repo.findChannel(code)
                .flatMap(c -> repo.findSale(c.saleId()))
                .filter(s -> !DRAFT.equals(s.status()))
                .map(GroupSaleService::modes)
                .orElse(ALL_MODES);
        if (!allowed.contains(mode)) {
            throw new BizException(
                    allowed.equals(List.of(PICKUP))
                            ? GrowthError.GRW_GROUP_SALE_PICKUP_ONLY
                            : allowed.equals(List.of(EXPRESS))
                                    ? GrowthError.GRW_GROUP_SALE_EXPRESS_ONLY
                                    : GrowthError.GRW_GROUP_SALE_MODE_UNAVAILABLE);
        }
    }

    @Override
    public void recordOpen(String code) {
        repo.addOpen(code);
    }

    @Override
    public PurchaseRecords records(String code, int limit) {
        ChannelRow c = channel(code);
        saleOf(c);
        long total = repo.countRecords(c.id());
        List<RecordRow> rows = repo.records(c.id(), Math.clamp(limit, 1, MAX_RECORDS));
        Map<String, List<PurchasedItem>> lines = new LinkedHashMap<>();
        for (LineRow l :
                repo.recordLines(rows.stream().map(RecordRow::parentOrderNo).toList())) {
            lines.computeIfAbsent(l.parentOrderNo(), k -> new ArrayList<>())
                    .add(new PurchasedItem(l.title(), l.quantity().stripTrailingZeros()));
        }
        List<PurchaseRecord> out = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            RecordRow r = rows.get(i);
            out.add(new PurchaseRecord(
                    Math.max(1, total - i),
                    PostViews.instant(r.paidAt()),
                    lines.getOrDefault(r.parentOrderNo(), List.of())));
        }
        return new PurchaseRecords(total, out);
    }

    /** 买家在截止前进了结算、截止后才提交的也归到这个群，所以只排除没发布过的。 */
    @Override
    @Transactional
    public void attributeOrders(String code, String parentOrderNo, List<String> orderNos) {
        ChannelRow c = repo.findChannel(code).orElse(null);
        if (c == null || orderNos == null) {
            return;
        }
        SaleRow s = repo.findSale(c.saleId()).orElse(null);
        if (s == null || DRAFT.equals(s.status())) {
            return;
        }
        for (String orderNo : orderNos) {
            repo.insertOrder(orderNo, parentOrderNo, s.id(), c.id(), now());
        }
    }

    private ChannelRow channel(String code) {
        return repo.findChannel(code).orElseThrow(GroupSaleService::notFound);
    }

    private SaleRow saleOf(ChannelRow c) {
        return repo.findSale(c.saleId()).filter(s -> !DRAFT.equals(s.status())).orElseThrow(GroupSaleService::notFound);
    }

    // ---------------------------------------------------------------- 后台

    @Override
    public List<GroupSaleSummary> list() {
        List<SaleRow> sales = repo.listSales(LIST_LIMIT);
        List<Long> saleIds = sales.stream().map(SaleRow::id).toList();
        Map<Long, GroupSaleStats> totals = new LinkedHashMap<>();
        for (ChannelStats c : channelStats(saleIds)) {
            totals.merge(
                    c.row().saleId(),
                    c.stats(),
                    (a, b) -> new GroupSaleStats(
                            a.opens() + b.opens(),
                            a.orders() + b.orders(),
                            a.sales().plus(b.sales())));
        }
        return sales.stream()
                .map(s -> new GroupSaleSummary(
                        s.id(),
                        s.title(),
                        PostViews.instant(s.endsAt()),
                        status(s),
                        GrowthJson.longs(s.productIdsJson()).size(),
                        totals.getOrDefault(s.id(), new GroupSaleStats(0, 0, Money.zero(SiteContext.currency())))))
                .toList();
    }

    @Override
    public GroupSaleDetail get(long saleId) {
        SaleRow s = sale(saleId);
        List<GroupSaleItem> items = items(GrowthJson.longs(s.productIdsJson()));
        return new GroupSaleDetail(
                s.id(),
                s.title(),
                s.messageText(),
                PostViews.instant(s.endsAt()),
                status(s),
                s.cardImageUrl(),
                s.cardImageUrl() != null && !snapshot(items).equals(s.cardSnapshot()),
                s.version(),
                PostViews.instant(s.publishedAt()),
                items,
                channelStats(List.of(saleId)).stream()
                        .map(c -> new GroupSaleChannel(
                                c.row().id(), c.row().code(), c.row().name(), c.stats()))
                        .toList(),
                modes(s));
    }

    @Override
    public GroupSaleDetail create(SaveGroupSaleCommand cmd) {
        SaleRow r = row(ids.nextId(), 0, cmd, null);
        repo.insertSale(r, cmd.operatorId(), now());
        return get(r.id());
    }

    @Override
    public GroupSaleDetail update(long saleId, int expectedVersion, SaveGroupSaleCommand cmd) {
        SaleRow old = sale(saleId);
        requireNotEnded(old);
        SaleRow r = row(saleId, expectedVersion, cmd, old);
        if (PUBLISHED.equals(old.status())) {
            requireReady(r);
        }
        if (repo.updateSale(r, now()) == 0) {
            throw new BizException(GrowthError.GRW_GROUP_SALE_CHANGED);
        }
        return get(saleId);
    }

    @Override
    public GroupSaleDetail publish(long saleId, int expectedVersion) {
        SaleRow s = sale(saleId);
        requireNotEnded(s);
        requireReady(s);
        if (repo.publish(saleId, expectedVersion, now()) == 0) {
            throw new BizException(GrowthError.GRW_GROUP_SALE_CHANGED);
        }
        return get(saleId);
    }

    @Override
    public GroupSaleDetail end(long saleId, int expectedVersion) {
        requireNotEnded(sale(saleId));
        if (repo.end(saleId, expectedVersion, now()) == 0) {
            throw new BizException(GrowthError.GRW_GROUP_SALE_CHANGED);
        }
        return get(saleId);
    }

    @Override
    public GroupSaleDetail addChannel(long saleId, String name) {
        requireNotEnded(sale(saleId));
        String n = text(name, 40);
        if (n == null) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        if (repo.channelsOf(List.of(saleId)).stream().anyMatch(c -> c.name().equalsIgnoreCase(n))) {
            throw new BizException(GrowthError.GRW_GROUP_SALE_CHANNEL_TAKEN);
        }
        try {
            repo.insertChannel(new ChannelRow(ids.nextId(), saleId, newCode(), n, 0), now());
        } catch (DuplicateKeyException e) {
            throw new BizException(GrowthError.GRW_GROUP_SALE_CHANNEL_TAKEN);
        }
        return get(saleId);
    }

    // ---------------------------------------------------------------- 内部

    private record ChannelStats(ChannelRow row, GroupSaleStats stats) {}

    private List<ChannelStats> channelStats(List<Long> saleIds) {
        Map<Long, StatRow> byChannel = new LinkedHashMap<>();
        repo.stats(saleIds).forEach(r -> byChannel.put(r.channelId(), r));
        return repo.channelsOf(saleIds).stream()
                .map(c -> {
                    StatRow r = byChannel.get(c.id());
                    return new ChannelStats(
                            c,
                            new GroupSaleStats(
                                    c.openCount(),
                                    r == null ? 0 : r.orders(),
                                    Money.of(r == null ? BigDecimal.ZERO : r.sales(), SiteContext.currency())));
                })
                .toList();
    }

    /** 截止时间过了就按已结束，不等任何任务改状态。 */
    private String status(SaleRow s) {
        return PUBLISHED.equals(s.status()) && !s.endsAt().isAfter(now()) ? ENDED : s.status();
    }

    /** 过了截止时间但没手工结束的仍可改（延长截止时间）。 */
    private static void requireNotEnded(SaleRow s) {
        if (ENDED.equals(s.status())) {
            throw new BizException(GrowthError.GRW_GROUP_SALE_ENDED);
        }
    }

    private void requireReady(SaleRow s) {
        List<GroupSaleItem> items = items(GrowthJson.longs(s.productIdsJson()));
        int wanted = GrowthJson.longs(s.productIdsJson()).size();
        boolean ready = wanted >= MIN_ITEMS
                && wanted <= MAX_ITEMS
                && items.size() == wanted
                && items.stream().allMatch(i -> i.price() != null && i.offerId() != null)
                && s.cardImageUrl() != null
                && s.endsAt().isAfter(now())
                && !repo.channelsOf(List.of(s.id())).isEmpty();
        if (!ready) {
            throw new BizException(GrowthError.GRW_GROUP_SALE_NOT_READY);
        }
    }

    private SaleRow row(long id, int version, SaveGroupSaleCommand cmd, SaleRow old) {
        String title = text(cmd.title(), 60);
        String message = text(cmd.messageText(), 500);
        List<Long> products = cmd.productIds() == null ? List.of() : List.copyOf(new LinkedHashSet<>(cmd.productIds()));
        if (title == null || cmd.endsAt() == null || products.size() > MAX_ITEMS) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        String image = cardImage(cmd.cardImageUrl());
        String snapshot = null;
        if (image != null) {
            // 换了图才重记快照；图没换时保留旧快照，商品或价格变了就能提示重新生成
            snapshot = old != null && image.equals(old.cardImageUrl()) ? old.cardSnapshot() : snapshot(items(products));
        }
        return new SaleRow(
                id,
                title,
                message,
                GrowthJson.write(products),
                image,
                snapshot,
                PostViews.utc(cmd.endsAt()),
                old == null ? DRAFT : old.status(),
                old == null ? null : old.publishedAt(),
                version,
                deliveryModes(cmd.deliveryModes(), old));
    }

    /** 没传：新建为快递与自提，修改时不变。按固定顺序存，逗号分隔。 */
    private static String deliveryModes(List<String> wanted, SaleRow old) {
        if (wanted == null) {
            return old == null ? String.join(",", DEFAULT_MODES) : old.deliveryModes();
        }
        if (wanted.isEmpty() || !ALL_MODES.containsAll(wanted)) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        return String.join(",", ALL_MODES.stream().filter(wanted::contains).toList());
    }

    private static List<String> modes(SaleRow s) {
        return List.of(s.deliveryModes().split(","));
    }

    /** 只收本站对象存储商品图前缀下的地址，防止把外部图片当卡片图发出去。 */
    private String cardImage(String url) {
        String u = text(url, 512);
        if (u == null) {
            return null;
        }
        ObjectStorage s = storage.getIfAvailable();
        if (s == null || !u.startsWith(s.publicUrl("product/"))) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        return u;
    }

    /**
     * 按整款算：颜色、尺寸各是一个商品 id，群友能在页面上选，所以是否有货、起价、是否只有一个规格都看同款全部在售规格。
     * 价格取有货规格里最低的（都没货时取在售里最低的），这样写“起”才对。
     */
    private List<GroupSaleItem> items(List<Long> productIds) {
        Map<Long, ProductFacts.Fact> chosen = facts.load(productIds);
        Map<Long, List<Long>> variants = new LinkedHashMap<>();
        Set<Long> all = new LinkedHashSet<>();
        for (ProductFacts.Fact f : chosen.values()) {
            List<Long> v = facts.onSaleVariants(f.familyId(), f.productId());
            variants.put(f.productId(), v);
            all.addAll(v);
        }
        Map<Long, ProductFacts.Fact> loaded = facts.load(List.copyOf(all));
        return chosen.values().stream()
                .map(f -> item(
                        f,
                        variants.get(f.productId()).stream()
                                .map(loaded::get)
                                .filter(v -> v != null && v.onSale())
                                .toList()))
                .toList();
    }

    private static GroupSaleItem item(ProductFacts.Fact chosen, List<ProductFacts.Fact> onSale) {
        List<ProductFacts.Fact> inStock =
                onSale.stream().filter(v -> v.sellable().signum() > 0).toList();
        List<ProductFacts.Fact> shown = inStock.isEmpty() ? onSale : inStock;
        ProductFacts.Fact cheapest = shown.stream()
                .min(Comparator.comparing(ProductFacts.Fact::price))
                .orElse(chosen);
        boolean varies =
                shown.stream().anyMatch(v -> v.priceVaries() || v.price().compareTo(cheapest.price()) != 0);
        int offers = onSale.stream().mapToInt(ProductFacts.Fact::offerCount).sum();
        return new GroupSaleItem(
                chosen.productId(),
                chosen.familyId(),
                chosen.title(),
                chosen.image(),
                money(cheapest.price()),
                money(cheapest.strike()),
                varies,
                cheapest.offerId(),
                offers == 1,
                !inStock.isEmpty());
    }

    private static Money money(BigDecimal v) {
        return v == null ? null : Money.of(v, SiteContext.currency());
    }

    /** 卡片图上只有主推（第一件）的图和价格。 */
    private static String snapshot(List<GroupSaleItem> items) {
        if (items.isEmpty()) {
            return "";
        }
        GroupSaleItem i = items.getFirst();
        return i.productId() + "="
                + (i.price() == null ? "" : i.price().amount().toPlainString()) + (i.priceVaries() ? "+" : "");
    }

    private SaleRow sale(long id) {
        return repo.findSale(id).orElseThrow(GroupSaleService::notFound);
    }

    private static BizException notFound() {
        return new BizException(GrowthError.GRW_GROUP_SALE_NOT_FOUND);
    }

    /** 去首尾空白；空为 null，超长抛 GRW_INVALID。 */
    private static String text(String raw, int max) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.strip();
        if (s.length() > max) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        return s;
    }

    private static String newCode() {
        StringBuilder b = new StringBuilder(10);
        for (int i = 0; i < 10; i++) {
            b.append(CODE_CHARS.charAt(RANDOM.nextInt(CODE_CHARS.length())));
        }
        return b.toString();
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
