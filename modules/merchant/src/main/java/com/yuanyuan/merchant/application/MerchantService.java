package com.yuanyuan.merchant.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteBrand;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.infrastructure.SellerMapper;
import com.yuanyuan.merchant.infrastructure.SellerRow;
import com.yuanyuan.merchant.infrastructure.ShopMapper;
import com.yuanyuan.merchant.infrastructure.ShopRow;
import com.yuanyuan.merchant.infrastructure.StoreMapper;
import com.yuanyuan.merchant.infrastructure.StoreRow;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class MerchantService implements MerchantApi {

    static final Set<String> STORE_STATUS = Set.of("ACTIVE", "DISABLED");

    /** 自营卖家类型（seller.type，一期平台是唯一卖家）。 */
    static final String SELF_OPERATED = "SELF_OPERATED";

    private final SellerMapper sellers;
    private final ShopMapper shops;
    private final StoreMapper stores;
    private final IdGenerator ids;
    private final Clock clock;

    MerchantService(SellerMapper sellers, ShopMapper shops, StoreMapper stores, IdGenerator ids, Clock clock) {
        this.sellers = sellers;
        this.shops = shops;
        this.stores = stores;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public SellerView getSeller(long sellerId) {
        SellerRow r = sellers.selectById(sellerId);
        if (r == null) {
            throw new BizException(
                    CommonError.COMMON_NOT_FOUND, MessageText.variant(CommonError.COMMON_NOT_FOUND, "merchant.seller"));
        }
        return new SellerView(r.id, displayName(r.type, r.name), r.type, r.status);
    }

    @Override
    public ShopView getShop(long shopId) {
        ShopRow r = shops.selectById(shopId);
        if (r == null) {
            throw new BizException(
                    CommonError.COMMON_NOT_FOUND, MessageText.variant(CommonError.COMMON_NOT_FOUND, "merchant.shop"));
        }
        SellerRow seller = sellers.selectById(r.sellerId);
        return new ShopView(
                r.id, r.sellerId, displayName(seller == null ? null : seller.type, r.name), r.logoUrl, r.status);
    }

    /**
     * 自营卖家与它的店铺对买家展示站点品牌名（用户 2026-12-17：品牌按业务身份配置，站点身份的 settings.brand.name）；
     * 二期入驻商家用自己库里的名称。
     */
    static String displayName(String sellerType, String stored) {
        return SELF_OPERATED.equals(sellerType) ? SiteBrand.name() : stored;
    }

    // ---------------- 门店（迭代 5 切片 5A） ----------------

    @Override
    public List<StoreView> listStores(long sellerId, boolean activeOnly) {
        QueryWrapper<StoreRow> q = new QueryWrapper<StoreRow>().eq("seller_id", sellerId);
        if (activeOnly) {
            q.eq("status", "ACTIVE");
        }
        return stores.selectList(q.orderByAsc("id")).stream()
                .map(MerchantService::view)
                .toList();
    }

    @Override
    public List<StoreView> getStores(List<Long> storeIds) {
        if (storeIds == null || storeIds.isEmpty()) {
            return List.of();
        }
        return stores.selectBatchIds(storeIds).stream()
                .map(MerchantService::view)
                .toList();
    }

    @Override
    public boolean canRedeemAt(long sellerId, long storeId) {
        StoreRow r = stores.selectById(storeId);
        return r != null && r.sellerId == sellerId && "ACTIVE".equals(r.status);
    }

    @Override
    @Transactional
    public StoreView saveStore(SaveStoreCommand cmd) {
        validate(cmd);
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        if (cmd.id() == null) {
            StoreRow r = new StoreRow();
            r.id = ids.nextId();
            r.sellerId = cmd.sellerId();
            fill(r, cmd);
            r.version = 0;
            r.createdAt = now;
            r.updatedAt = now;
            stores.insert(r);
            return view(r);
        }
        StoreRow cur = stores.selectById(cmd.id());
        if (cur == null || cur.sellerId != cmd.sellerId()) {
            throw new BizException(
                    CommonError.COMMON_NOT_FOUND, MessageText.variant(CommonError.COMMON_NOT_FOUND, "merchant.store"));
        }
        int expected = cmd.expectedVersion() == null ? cur.version : cmd.expectedVersion();
        StoreRow r = new StoreRow();
        fill(r, cmd);
        r.updatedAt = now;
        r.version = expected + 1;
        int n = stores.update(
                r, new UpdateWrapper<StoreRow>().eq("id", cmd.id()).eq("version", expected));
        if (n == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        return view(stores.selectById(cmd.id()));
    }

    private static void fill(StoreRow r, SaveStoreCommand cmd) {
        r.name = cmd.name().trim();
        r.address = cmd.address().trim();
        r.city = cmd.city().trim();
        r.state = cmd.state().trim().toUpperCase(Locale.ROOT);
        r.zip = cmd.zip().trim();
        r.timezone = cmd.timezone() == null || cmd.timezone().isBlank()
                ? SiteContext.businessZone().getId()
                : cmd.timezone();
        r.status = cmd.status() == null ? "ACTIVE" : cmd.status().toUpperCase(Locale.ROOT);
    }

    static void validate(SaveStoreCommand cmd) {
        if (blank(cmd.name())
                || blank(cmd.address())
                || blank(cmd.city())
                || blank(cmd.zip())
                || cmd.state() == null
                || !cmd.state().trim().matches("[A-Za-z]{2}")) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "merchant.storeFields"));
        }
        if (cmd.name().trim().length() > 128 || cmd.address().trim().length() > 255) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "merchant.storeFields"));
        }
        if (cmd.status() != null && !STORE_STATUS.contains(cmd.status().toUpperCase(Locale.ROOT))) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "merchant.storeStatus"));
        }
        if (cmd.timezone() != null && !cmd.timezone().isBlank()) {
            try {
                ZoneId.of(cmd.timezone());
            } catch (DateTimeException e) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "merchant.storeTimezone"));
            }
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static StoreView view(StoreRow r) {
        return new StoreView(
                r.id, r.sellerId, r.name, r.address, r.city, r.state, r.zip, r.timezone, r.status, r.version);
    }
}
