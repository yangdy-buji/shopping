package com.yuanyuan.merchant.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.merchant.api.MerchantError;
import com.yuanyuan.merchant.api.SellerAccountApi;
import com.yuanyuan.merchant.api.SellerPermissions;
import com.yuanyuan.merchant.api.SellerRole;
import com.yuanyuan.merchant.api.SellerStatus;
import com.yuanyuan.merchant.infrastructure.SellerMapper;
import com.yuanyuan.merchant.infrastructure.SellerRow;
import com.yuanyuan.merchant.infrastructure.SellerStaffMapper;
import com.yuanyuan.merchant.infrastructure.SellerStaffRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 商家员工账号（变更 iteration-5 #1065）。 */
@Service
class SellerAccountService implements SellerAccountApi {

    static final String INVITED = "INVITED";
    static final String ACTIVE = "ACTIVE";
    static final String DISABLED = "DISABLED";

    private static final Pattern EMAIL = Pattern.compile("[^@\\s]{1,64}@[^@\\s]+\\.[^@\\s]{2,}");

    private final SellerStaffMapper staff;
    private final SellerMapper sellers;
    private final IdGenerator ids;
    private final Clock clock;

    SellerAccountService(SellerStaffMapper staff, SellerMapper sellers, IdGenerator ids, Clock clock) {
        this.staff = staff;
        this.sellers = sellers;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public StaffSession login(String verifiedEmail) {
        SellerStaffRow r = staff.selectOne(new QueryWrapper<SellerStaffRow>().eq("login_email", email(verifiedEmail)));
        SellerRow seller = r == null ? null : sellers.selectById(r.sellerId);
        // 条件更新：与停用并发时不会把停用的账号改回来
        if (seller == null
                || SellerStatus.CLOSED.equals(seller.status)
                || staff.update(
                                null,
                                new UpdateWrapper<SellerStaffRow>()
                                        .eq("id", r.id)
                                        .ne("status", DISABLED)
                                        .set("status", ACTIVE)
                                        .set("last_login_at", now())
                                        .set("updated_at", now()))
                        == 0) {
            throw new BizException(MerchantError.MERCHANT_NO_ACCOUNT);
        }
        return session(staff.selectById(r.id), seller);
    }

    @Override
    public boolean canSignIn(String email) {
        SellerStaffRow r = staff.selectOne(new QueryWrapper<SellerStaffRow>().eq("login_email", email(email)));
        if (r == null || DISABLED.equals(r.status)) {
            return false;
        }
        SellerRow seller = sellers.selectById(r.sellerId);
        return seller != null && !SellerStatus.CLOSED.equals(seller.status);
    }

    @Override
    public Optional<StaffSession> session(long staffId, int sessionEpoch) {
        SellerStaffRow r = staff.selectById(staffId);
        if (r == null || !ACTIVE.equals(r.status) || r.sessionEpoch != sessionEpoch) {
            return Optional.empty();
        }
        SellerRow seller = sellers.selectById(r.sellerId);
        return seller == null || SellerStatus.CLOSED.equals(seller.status)
                ? Optional.empty()
                : Optional.of(session(r, seller));
    }

    @Override
    public List<StaffView> listStaff(long sellerId) {
        return staff
                .selectList(new QueryWrapper<SellerStaffRow>()
                        .eq("seller_id", sellerId)
                        .orderByAsc("id"))
                .stream()
                .map(SellerAccountService::view)
                .toList();
    }

    @Override
    @Transactional
    public StaffView inviteStaff(long sellerId, String email, String name, SellerRole role) {
        LocalDateTime now = now();
        SellerStaffRow r = new SellerStaffRow();
        r.id = ids.nextId();
        r.sellerId = sellerId;
        r.loginEmail = email(email);
        r.name = name(name);
        r.role = role(role);
        r.status = INVITED;
        r.sessionEpoch = 0;
        r.version = 0;
        r.createdAt = now;
        r.updatedAt = now;
        try {
            staff.insert(r);
        } catch (DuplicateKeyException e) {
            throw new BizException(MerchantError.MERCHANT_EMAIL_TAKEN);
        }
        return view(r);
    }

    @Override
    @Transactional
    public StaffView updateStaff(long sellerId, long operatorId, long staffId, UpdateStaff cmd) {
        SellerStaffRow r = staff.selectById(staffId);
        if (r == null || r.sellerId != sellerId) {
            throw new BizException(MerchantError.MERCHANT_STAFF_NOT_FOUND);
        }
        SellerRole role = role(cmd.role());
        if (staffId == operatorId && (!cmd.enabled() || role != r.role)) {
            throw new BizException(MerchantError.MERCHANT_STAFF_SELF);
        }
        boolean disabled = DISABLED.equals(r.status);
        // 恢复后回到“没登录过就还是已邀请”
        String status = !cmd.enabled() ? DISABLED : !disabled ? r.status : r.lastLoginAt == null ? INVITED : ACTIVE;
        UpdateWrapper<SellerStaffRow> set = new UpdateWrapper<SellerStaffRow>()
                .eq("id", staffId)
                .eq("version", cmd.expectedVersion())
                // 首次登录不改 version：状态也要没变过，否则会把刚激活的账号写回“已邀请”
                .eq("status", r.status)
                .set("name", name(cmd.name()))
                .set("role", role)
                .set("status", status)
                .set("updated_at", now())
                .setSql("version = version + 1");
        if (!cmd.enabled() && !disabled) {
            set.setSql("session_epoch = session_epoch + 1");
        }
        if (staff.update(null, set) == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        return view(staff.selectById(staffId));
    }

    /** 审核通过前只有店长能填资料；暂停期间不能动商品，其余照旧（已有订单要继续履约）。 */
    static Set<String> permissions(SellerRole role, String sellerStatus) {
        return switch (sellerStatus) {
            case SellerStatus.ACTIVE -> role.permissions();
            case SellerStatus.SUSPENDED ->
                role.permissions().stream()
                        .filter(p -> !SellerPermissions.PRODUCT.equals(p))
                        .collect(Collectors.toUnmodifiableSet());
            case SellerStatus.ONBOARDING -> role == SellerRole.OWNER ? Set.of(SellerPermissions.PROFILE) : Set.of();
            default -> Set.of();
        };
    }

    private static StaffSession session(SellerStaffRow r, SellerRow seller) {
        return new StaffSession(
                r.id,
                r.sellerId,
                seller.name,
                seller.status,
                r.name,
                r.role,
                permissions(r.role, seller.status),
                r.sessionEpoch);
    }

    static StaffView view(SellerStaffRow r) {
        return new StaffView(
                r.id, r.loginEmail, r.name, r.role, r.status, instant(r.lastLoginAt), instant(r.createdAt), r.version);
    }

    static String email(String v) {
        String s = v == null ? "" : v.strip().toLowerCase(Locale.ROOT);
        if (s.length() > 254 || !EMAIL.matcher(s).matches()) {
            throw new BizException(MerchantError.MERCHANT_EMAIL_INVALID);
        }
        return s;
    }

    static String name(String v) {
        String s = v == null ? "" : v.strip();
        if (s.isEmpty() || s.length() > 64) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return s;
    }

    private static SellerRole role(SellerRole role) {
        if (role == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return role;
    }

    static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
