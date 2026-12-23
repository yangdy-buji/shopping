package com.yuanyuan.search.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.search.api.FloorType;
import com.yuanyuan.search.api.HomeApi;
import com.yuanyuan.search.api.MerchandisingAdminApi;
import com.yuanyuan.search.api.SearchApi.ItemCardView;
import com.yuanyuan.search.api.SearchError;
import com.yuanyuan.search.api.SortType;
import com.yuanyuan.search.application.SearchCatalogSource.FrontendCategory;
import com.yuanyuan.search.domain.FloorContent;
import com.yuanyuan.search.infrastructure.HomeConfigMapper;
import com.yuanyuan.search.infrastructure.HomeConfigRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 首页楼层（home_config，CMS 简版）：管理后台维护，买家端读取。买家读取结果在本实例缓存 60 秒，楼层变更时失效。
 * 商品楼层经搜索索引取卡片（与列表同一口径的价格与有货状态）；类目入口按前台类目树解析名称与 slug。
 */
@Service
class HomeService implements HomeApi, MerchandisingAdminApi {

    private static final Logger log = LoggerFactory.getLogger(HomeService.class);
    static final Duration CACHE_TTL = Duration.ofSeconds(60);
    /** 全站内容借用的页面名：只放 ANNOUNCEMENT（顶部公告，#1044）与 HERO（首页首屏文案，#1045），不是买家能打开的页面。 */
    static final String SITE = "SITE";

    static final Set<String> PAGES = Set.of("HOME", "CATEGORY_LANDING", SITE);
    static final String DRAFT = "DRAFT";
    static final String PUBLISHED = "PUBLISHED";
    static final String OFFLINE = "OFFLINE";
    /** 首页没有任何有效楼层时的默认“新品”楼层（不落库，id 固定为 0）与其商品数。 */
    static final long DEFAULT_FLOOR_ID = 0L;

    static final int DEFAULT_FLOOR_SIZE = 24;
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private final HomeConfigMapper floors;
    private final SearchService search;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    private record Cached(HomeView view, Instant expiresAt) {}

    private record CachedAnnouncement(Optional<AnnouncementView> view, Instant expiresAt) {}

    private volatile CachedAnnouncement announcementCache;

    private record CachedHero(Optional<HeroView> view, Instant expiresAt) {}

    private volatile CachedHero heroCache;

    /** 只能放在页面 SITE 的类型。 */
    private static final Set<FloorType> SITE_TYPES = Set.of(FloorType.ANNOUNCEMENT, FloorType.HERO);

    HomeService(HomeConfigMapper floors, SearchService search, Clock clock) {
        this.floors = floors;
        this.search = search;
        this.clock = clock;
    }

    // ---------- 买家端 ----------

    @Override
    public HomeView getHome(String page) {
        String p = page(page);
        Instant now = clock.instant();
        Cached c = cache.get(p);
        if (c != null && c.expiresAt().isAfter(now)) {
            return c.view();
        }
        HomeView view = resolve(p, rows(p, Set.of(PUBLISHED)), now);
        cache.put(p, new Cached(view, now.plus(CACHE_TTL)));
        return view;
    }

    @Override
    public Optional<AnnouncementView> currentAnnouncement() {
        Instant now = clock.instant();
        CachedAnnouncement c = announcementCache;
        if (c != null && c.expiresAt().isAfter(now)) {
            return c.view();
        }
        Optional<AnnouncementView> view = Optional.empty();
        for (HomeConfigRow r : rows(SITE, Set.of(PUBLISHED))) {
            if (!activeAt(r, now) || !FloorType.ANNOUNCEMENT.name().equals(r.floorType)) {
                continue;
            }
            try {
                FloorContent.Announcement a = FloorContent.announcement(content(r));
                view = Optional.of(new AnnouncementView(a.text(), a.link()));
                break;
            } catch (BizException | IllegalArgumentException e) {
                log.warn("skip invalid announcement {}: {}", r.id, e.getMessage());
            }
        }
        announcementCache = new CachedAnnouncement(view, now.plus(CACHE_TTL));
        return view;
    }

    @Override
    public Optional<HeroView> currentHero() {
        Instant now = clock.instant();
        CachedHero c = heroCache;
        if (c != null && c.expiresAt().isAfter(now)) {
            return c.view();
        }
        Optional<HeroView> view = Optional.empty();
        for (HomeConfigRow r : rows(SITE, Set.of(PUBLISHED))) {
            if (!activeAt(r, now) || !FloorType.HERO.name().equals(r.floorType)) {
                continue;
            }
            try {
                FloorContent.Hero h = FloorContent.hero(content(r));
                view = Optional.of(
                        new HeroView(h.eyebrow(), h.titleLine1(), h.titleLine2(), h.body(), h.ctaLabel(), h.ctaLink()));
                break;
            } catch (BizException | IllegalArgumentException e) {
                log.warn("skip invalid hero {}: {}", r.id, e.getMessage());
            }
        }
        heroCache = new CachedHero(view, now.plus(CACHE_TTL));
        return view;
    }

    private void evict(String page) {
        cache.remove(page);
        if (SITE.equals(page)) {
            announcementCache = null;
            heroCache = null;
        }
    }

    @Override
    public HomeView preview(String page, Instant at) {
        String p = page(page);
        return resolve(p, rows(p, Set.of(DRAFT, PUBLISHED)), at == null ? clock.instant() : at);
    }

    private List<HomeConfigRow> rows(String page, Set<String> statuses) {
        return floors.selectList(new QueryWrapper<HomeConfigRow>()
                .eq("page", page)
                .in("status", statuses)
                .orderByAsc("sort", "id"));
    }

    private HomeView resolve(String page, List<HomeConfigRow> rows, Instant at) {
        List<FloorView> out = new ArrayList<>();
        for (HomeConfigRow r : rows) {
            if (!activeAt(r, at)) {
                continue;
            }
            try {
                FloorView v = floorView(r);
                if (v != null) {
                    out.add(v);
                }
            } catch (BizException | IllegalArgumentException e) {
                log.warn("skip invalid home floor {}: {}", r.id, e.getMessage());
            }
        }
        if (out.isEmpty() && "HOME".equals(page)) {
            FloorView fallback = defaultFloor();
            if (fallback != null) {
                out.add(fallback);
            }
        }
        return new HomeView(page, out);
    }

    /**
     * 首页兜底：运营未配置楼层（或全部过期 / 无效）时按上架时间取最新商品，避免新环境首页空白（主流电商首页总有商品）。
     * 与商品楼层同口径经索引取卡片；搜索不可用时 cardsByQuery 返回空，楼层不展示。标题留空，由前端按语言显示。
     */
    private FloorView defaultFloor() {
        List<ItemCardView> items = search.cardsByQuery(null, null, SortType.NEWEST, DEFAULT_FLOOR_SIZE);
        return items.isEmpty()
                ? null
                : new FloorView(DEFAULT_FLOOR_ID, FloorType.PRODUCT_LIST, null, null, null, items);
    }

    private static boolean activeAt(HomeConfigRow r, Instant at) {
        LocalDateTime t = LocalDateTime.ofInstant(at, ZoneOffset.UTC);
        return (r.startAt == null || !r.startAt.isAfter(t)) && (r.endAt == null || r.endAt.isAfter(t));
    }

    private FloorView floorView(HomeConfigRow r) {
        FloorType type = FloorType.valueOf(r.floorType);
        Map<String, Object> content = content(r);
        return switch (type) {
            case BANNER ->
                new FloorView(
                        r.id,
                        type,
                        r.title,
                        FloorContent.banners(content).stream()
                                .map(b -> new BannerView(b.image(), b.alt(), b.link()))
                                .toList(),
                        null,
                        null);
            case CATEGORY_ENTRY -> {
                List<CategoryEntryView> cats = new ArrayList<>();
                for (Long id : FloorContent.categoryIds(content)) {
                    search.category(id).ifPresent(c -> cats.add(entry(c)));
                }
                yield cats.isEmpty() ? null : new FloorView(r.id, type, r.title, null, cats, null);
            }
            case PRODUCT_LIST -> {
                FloorContent.ProductList pl = FloorContent.productList(content);
                List<ItemCardView> items = pl.productIds() != null
                        ? search.cardsByIds(pl.productIds())
                        : search.cardsByQuery(pl.keyword(), pl.categoryId(), pl.sort(), pl.limit());
                yield items.isEmpty() ? null : new FloorView(r.id, type, r.title, null, null, items);
            }
            case RECENTLY_VIEWED, COUPON_ENTRY -> new FloorView(r.id, type, r.title, null, null, null);
            // 公告不是楼层：经 currentAnnouncement 读取
            case ANNOUNCEMENT, HERO -> null;
        };
    }

    private static CategoryEntryView entry(FrontendCategory c) {
        return new CategoryEntryView(c.id(), c.name(), c.slug(), c.image());
    }

    // ---------- 管理后台 ----------

    @Override
    public List<FloorAdminView> listFloors(String page) {
        return floors
                .selectList(
                        new QueryWrapper<HomeConfigRow>().eq("page", page(page)).orderByAsc("sort", "id"))
                .stream()
                .map(this::adminView)
                .toList();
    }

    /**
     * 新建或修改首页楼层：类型必填，标题不超过 128 字，结束时间须晚于开始，内容按类型规范化后存 JSON。
     * 新建写 home_config（DRAFT，排在该页最后，sort 步长 10）；修改须带版本，按 id + version 条件更新，影响 0 行抛 COMMON_CONFLICT。
     * 保存后清掉该页的缓存；不改发布状态（发布与下线另有方法）。
     */
    @Override
    @Transactional
    public FloorAdminView saveFloor(SaveFloorCommand cmd) {
        if (cmd.type() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "search.floorTypeRequired"));
        }
        String title = cmd.title() == null || cmd.title().isBlank()
                ? null
                : cmd.title().strip();
        if (title != null && title.length() > 128) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "search.floorTitleTooLong"));
        }
        if (cmd.startAt() != null && cmd.endAt() != null && !cmd.endAt().isAfter(cmd.startAt())) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "search.floorTimeRange"));
        }
        // 公告与首屏文案只能放在页面 SITE，SITE 也只放这两种（新建看请求的页面，修改看已有行的页面）
        String targetPage = cmd.id() == null ? page(cmd.page()) : require(cmd.id()).page;
        if (SITE_TYPES.contains(cmd.type()) != SITE.equals(targetPage)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "search.announcementPage"));
        }
        String content = json.writeValueAsString(FloorContent.normalize(cmd.type(), cmd.content()));
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        HomeConfigRow row;
        if (cmd.id() == null) {
            String page = page(cmd.page());
            row = new HomeConfigRow();
            row.page = page;
            row.floorType = cmd.type().name();
            row.title = title;
            row.content = content;
            row.sort = nextSort(page);
            row.startAt = utc(cmd.startAt());
            row.endAt = utc(cmd.endAt());
            row.status = DRAFT;
            row.version = 0;
            row.updatedBy = cmd.operatorId();
            row.createdAt = now;
            row.updatedAt = now;
            floors.insert(row);
        } else {
            row = require(cmd.id());
            if (cmd.version() == null) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "search.versionRequired"));
            }
            UpdateWrapper<HomeConfigRow> w = new UpdateWrapper<HomeConfigRow>()
                    .eq("id", cmd.id())
                    .eq("version", cmd.version())
                    .set("floor_type", cmd.type().name())
                    .set("title", title)
                    .set("content", content)
                    .set("start_at", utc(cmd.startAt()))
                    .set("end_at", utc(cmd.endAt()))
                    .set("version", cmd.version() + 1)
                    .set("updated_by", cmd.operatorId())
                    .set("updated_at", now);
            if (floors.update(null, w) == 0) {
                throw new BizException(CommonError.COMMON_CONFLICT);
            }
            row = require(cmd.id());
        }
        evict(row.page);
        return adminView(row);
    }

    @Override
    @Transactional
    public void publishFloor(long floorId, int version, long operatorId) {
        transition(floorId, version, operatorId, Set.of(DRAFT, OFFLINE), PUBLISHED);
    }

    @Override
    @Transactional
    public void offlineFloor(long floorId, int version, long operatorId) {
        transition(floorId, version, operatorId, Set.of(DRAFT, PUBLISHED), OFFLINE);
    }

    private void transition(long floorId, int version, long operatorId, Set<String> from, String to) {
        HomeConfigRow row = require(floorId);
        if (!from.contains(row.status)) {
            throw new BizException(SearchError.CMS_FLOOR_STATE_INVALID);
        }
        int n = floors.update(
                null,
                new UpdateWrapper<HomeConfigRow>()
                        .eq("id", floorId)
                        .eq("version", version)
                        .eq("status", row.status)
                        .set("status", to)
                        .set("version", version + 1)
                        .set("updated_by", operatorId)
                        .set("updated_at", LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
        if (n == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        evict(row.page);
    }

    @Override
    @Transactional
    public void reorderFloors(String page, List<Long> floorIds, long operatorId) {
        String p = page(page);
        List<HomeConfigRow> all = floors.selectList(
                new QueryWrapper<HomeConfigRow>().eq("page", p).orderByAsc("sort", "id"));
        List<Long> order = new ArrayList<>();
        for (Long id : floorIds == null ? List.<Long>of() : floorIds) {
            if (all.stream().noneMatch(r -> r.id.equals(id))) {
                throw new BizException(SearchError.CMS_FLOOR_NOT_FOUND);
            }
            if (!order.contains(id)) {
                order.add(id);
            }
        }
        all.stream().map(r -> r.id).filter(id -> !order.contains(id)).forEach(order::add);
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        for (int i = 0; i < order.size(); i++) {
            floors.update(
                    null,
                    new UpdateWrapper<HomeConfigRow>()
                            .eq("id", order.get(i))
                            .set("sort", (i + 1) * 10)
                            .set("updated_by", operatorId)
                            .set("updated_at", now));
        }
        evict(p);
    }

    private int nextSort(String page) {
        HomeConfigRow last = floors.selectOne(new QueryWrapper<HomeConfigRow>()
                .eq("page", page)
                .orderByDesc("sort")
                .last("LIMIT 1"));
        return last == null ? 10 : last.sort + 10;
    }

    private HomeConfigRow require(long id) {
        HomeConfigRow row = floors.selectById(id);
        if (row == null) {
            throw new BizException(SearchError.CMS_FLOOR_NOT_FOUND);
        }
        return row;
    }

    private Map<String, Object> content(HomeConfigRow r) {
        return r.content == null ? Map.of() : json.readValue(r.content, MAP);
    }

    private FloorAdminView adminView(HomeConfigRow r) {
        return new FloorAdminView(
                r.id,
                r.page,
                FloorType.valueOf(r.floorType),
                r.title,
                content(r),
                r.sort,
                instant(r.startAt),
                instant(r.endAt),
                r.status,
                r.version,
                r.updatedBy,
                instant(r.updatedAt));
    }

    private static String page(String page) {
        String p = page == null || page.isBlank() ? "HOME" : page.strip().toUpperCase(java.util.Locale.ROOT);
        if (!PAGES.contains(p)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "search.unknownPage"));
        }
        return p;
    }

    private static LocalDateTime utc(Instant i) {
        return i == null ? null : LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
