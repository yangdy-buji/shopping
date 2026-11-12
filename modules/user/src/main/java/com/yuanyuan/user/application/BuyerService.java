package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.inventory.api.ShippingZoneQueryApi;
import com.yuanyuan.user.api.BuyerApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.AddressNormalizer;
import com.yuanyuan.user.domain.BuyerProfileRules;
import com.yuanyuan.user.domain.BuyerStatus;
import com.yuanyuan.user.infrastructure.UserAddressMapper;
import com.yuanyuan.user.infrastructure.UserAddressRow;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class BuyerService implements BuyerApi {

    private static final Logger log = LoggerFactory.getLogger(BuyerService.class);
    static final int MAX_ADDRESSES = 20;
    private static final Pattern ZIP = Pattern.compile("^\\d{5}(-\\d{4})?$");
    private static final Pattern STATE = Pattern.compile("^[A-Z]{2}$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9 ()\\-]{10,20}$");

    private final UserMapper users;
    private final UserAddressMapper addresses;
    private final AddressVerifier verifier;
    private final ShippingZoneQueryApi zones;
    private final Clock clock;

    BuyerService(
            UserMapper users,
            UserAddressMapper addresses,
            AddressVerifier verifier,
            ShippingZoneQueryApi zones,
            Clock clock) {
        this.users = users;
        this.addresses = addresses;
        this.verifier = verifier;
        this.zones = zones;
        this.clock = clock;
    }

    @Override
    public BuyerView getBuyer(long userId) {
        UserRow u = users.selectById(userId);
        if (u == null) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        return new BuyerView(u.id, u.email, u.nickname, u.status);
    }

    @Override
    public BuyerView updateProfile(long userId, UpdateProfileCommand cmd) {
        if (cmd != null && cmd.avatarUrl() != null && !cmd.avatarUrl().isBlank()) {
            throw new BizException(
                    UserError.USER_PROFILE_INVALID,
                    MessageText.variant(UserError.USER_PROFILE_INVALID, "avatarUnsupported"));
        }
        String nickname = BuyerProfileRules.normalizeNickname(cmd == null ? null : cmd.nickname());
        BuyerProfileRules.check(nickname).ifPresent(p -> {
            throw new BizException(
                    UserError.USER_PROFILE_INVALID, MessageText.variant(UserError.USER_PROFILE_INVALID, p.variant()));
        });
        UserRow u = users.selectById(userId);
        if (u == null || BuyerStatus.CLOSED.is(u.status)) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        if (nickname.equals(u.nickname)) {
            return new BuyerView(u.id, u.email, u.nickname, u.status);
        }
        // 条件更新：WHERE version = 读到的版本且未注销，影响 0 行即冲突（总纲 §11）
        int updated = users.update(
                null,
                new UpdateWrapper<UserRow>()
                        .eq("id", userId)
                        .eq("version", u.version)
                        .ne("status", BuyerStatus.CLOSED.name())
                        .set("nickname", nickname)
                        .set("version", u.version + 1)
                        .set("updated_at", now()));
        if (updated == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        return new BuyerView(u.id, u.email, nickname, u.status);
    }

    @Override
    public List<AddressView> listAddresses(long userId) {
        return addresses
                .selectList(new QueryWrapper<UserAddressRow>()
                        .eq("user_id", userId)
                        .eq("deleted", 0)
                        .orderByDesc("is_default")
                        .orderByDesc("updated_at"))
                .stream()
                .map(BuyerService::view)
                .toList();
    }

    @Override
    @Transactional
    public AddressView saveAddress(long userId, SaveAddressCommand cmd) {
        Address a = clean(cmd.address());
        validate(a);
        LocalDateTime now = now();
        UserAddressRow row;
        if (cmd.addressId() == null) {
            long count = addresses.selectCount(
                    new QueryWrapper<UserAddressRow>().eq("user_id", userId).eq("deleted", 0));
            if (count >= MAX_ADDRESSES) {
                throw new BizException(UserError.USER_ADDRESS_LIMIT);
            }
            row = new UserAddressRow();
            row.userId = userId;
            row.deleted = false;
            row.version = 0;
            row.createdAt = now;
            // 第一个地址自动成为默认地址
            row.isDefault = cmd.asDefault() || count == 0;
        } else {
            row = owned(userId, cmd.addressId());
            if (cmd.version() != null && !cmd.version().equals(row.version)) {
                throw new BizException(CommonError.COMMON_CONFLICT);
            }
            row.isDefault = cmd.asDefault() || Boolean.TRUE.equals(row.isDefault);
        }
        row.receiverName = a.receiverName();
        row.phone = a.phone();
        row.country = a.country();
        row.region = a.region();
        row.city = a.city();
        row.addressLine1 = a.line1();
        row.addressLine2 = a.line2();
        row.postalCode = a.postalCode();
        row.verified = cmd.verified();
        AddressVerifier.Verification local = classifyOnly(a);
        row.isPoBox = local.poBox();
        row.isMilitary = local.military();
        row.normalizedHash = AddressNormalizer.normalizedHash(a);
        row.updatedAt = now;
        if (row.isDefault) {
            clearDefault(userId);
        }
        if (row.id == null) {
            addresses.insert(row);
        } else {
            // 条件更新：WHERE version = 旧版本，影响 0 行即冲突（总纲 §11）
            int expected = row.version;
            row.version = expected + 1;
            int updated = addresses.update(
                    row, new QueryWrapper<UserAddressRow>().eq("id", row.id).eq("version", expected));
            if (updated == 0) {
                throw new BizException(CommonError.COMMON_CONFLICT);
            }
        }
        return view(row);
    }

    @Override
    @Transactional
    public void deleteAddress(long userId, long addressId) {
        UserAddressRow row = owned(userId, addressId);
        row.deleted = true;
        boolean wasDefault = Boolean.TRUE.equals(row.isDefault);
        row.isDefault = false;
        row.updatedAt = now();
        addresses.updateById(row);
        if (wasDefault) {
            addresses
                    .selectList(new QueryWrapper<UserAddressRow>()
                            .eq("user_id", userId)
                            .eq("deleted", 0)
                            .orderByDesc("updated_at")
                            .last("LIMIT 1"))
                    .stream()
                    .findFirst()
                    .ifPresent(next -> {
                        next.isDefault = true;
                        addresses.updateById(next);
                    });
        }
    }

    @Override
    public AddressSnapshot addressForOrder(long userId, long addressId) {
        UserAddressRow r = owned(userId, addressId);
        return new AddressSnapshot(
                r.id,
                address(r),
                r.normalizedHash,
                Boolean.TRUE.equals(r.isPoBox),
                Boolean.TRUE.equals(r.isMilitary),
                r.residential);
    }

    @Override
    public AddressVerifyResult verifyAddress(Address raw) {
        Address a = clean(raw);
        validate(a);
        try {
            AddressVerifier.Verification v = verifier.verify(input(a));
            Address suggested = v.suggested() == null
                    ? null
                    : new Address(
                            a.receiverName(),
                            a.phone(),
                            v.suggested().country(),
                            v.suggested().region(),
                            v.suggested().city(),
                            v.suggested().line1(),
                            v.suggested().line2(),
                            v.suggested().postalCode());
            return new AddressVerifyResult(
                    v.deliverable(), false, suggested, v.poBox(), v.military(), v.residential(), v.messages());
        } catch (BizException e) {
            // 渠道不可用：跳过校验并提示买家自行核对（非功能与安全基线 §4）
            log.warn("address verification skipped: {}", e.code());
            AddressVerifier.Verification local = classifyOnly(a);
            return new AddressVerifyResult(
                    false,
                    true,
                    null,
                    local.poBox(),
                    local.military(),
                    null,
                    List.of("We couldn't verify this address right now. Please double-check it before saving."));
        }
    }

    private AddressVerifier.Verification classifyOnly(Address a) {
        // 分类规则与渠道一致：PO Box 与军邮州代码
        boolean poBox = Pattern.compile("\\b(P\\.?\\s*O\\.?\\s*BOX|POST\\s+OFFICE\\s+BOX)\\b", Pattern.CASE_INSENSITIVE)
                .matcher(a.line1() + " " + (a.line2() == null ? "" : a.line2()))
                .find();
        boolean military = List.of("AA", "AE", "AP").contains(a.region());
        return new AddressVerifier.Verification(false, null, poBox, military, null, List.of());
    }

    private void validate(Address a) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (blank(a.receiverName())) {
            fields.put("receiverName", "Enter the recipient's name.");
        }
        if (blank(a.phone()) || !PHONE.matcher(a.phone()).matches()) {
            fields.put("phone", "Enter a valid phone number.");
        }
        if (blank(a.line1())) {
            fields.put("line1", "Enter a street address.");
        }
        if (blank(a.city())) {
            fields.put("city", "Enter a city.");
        }
        if (blank(a.region()) || !STATE.matcher(a.region()).matches()) {
            fields.put("region", "Select a state.");
        }
        if (blank(a.postalCode()) || !ZIP.matcher(a.postalCode()).matches()) {
            fields.put("postalCode", "Enter a 5-digit ZIP code.");
        }
        if (!"US".equals(a.country())) {
            fields.put("country", "We currently ship within the United States only.");
        }
        if (!fields.containsKey("region") && !fields.containsKey("postalCode") && zipOutsideState(a)) {
            fields.put(
                    "postalCode",
                    DefaultMessages.find(MessageText.of("user.address.zipStateMismatch", a.region()))
                            .orElse("This ZIP code isn't in the selected state."));
        }
        if (!fields.isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.of(CommonError.COMMON_INVALID_ARGUMENT),
                    Map.of("fields", fields));
        }
    }

    /**
     * ZIP 与州一致性（变更 iteration-5 #732，UAT E12）：按 zip3_region（库存 ShippingZoneQueryApi.stateOfZip）推导 ZIP 所属州，
     * 与所选州不一致则拒绝。只在新建、编辑与校验地址时判定；存量地址结算时不拦（#733）。未知前缀放行（种子表没有覆盖的前缀不误拒）。
     */
    private boolean zipOutsideState(Address a) {
        if (zones == null) {
            return false;
        }
        String expected = zones.stateOfZip(a.postalCode());
        return expected != null && !expected.equals(a.region());
    }

    private static Address clean(Address a) {
        if (a == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return new Address(
                trim(a.receiverName()),
                trim(a.phone()),
                a.country() == null ? "US" : a.country().trim().toUpperCase(),
                a.region() == null ? null : a.region().trim().toUpperCase(),
                trim(a.city()),
                trim(a.line1()),
                blank(a.line2()) ? null : a.line2().trim(),
                trim(a.postalCode()));
    }

    private UserAddressRow owned(long userId, long addressId) {
        UserAddressRow r = addresses.selectById(addressId);
        if (r == null || r.userId != userId || Boolean.TRUE.equals(r.deleted)) {
            throw new BizException(UserError.USER_ADDRESS_NOT_FOUND);
        }
        return r;
    }

    private void clearDefault(long userId) {
        addresses.update(
                null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<UserAddressRow>()
                        .eq("user_id", userId)
                        .eq("is_default", 1)
                        .set("is_default", 0));
    }

    private static AddressVerifier.AddressInput input(Address a) {
        return new AddressVerifier.AddressInput(
                a.receiverName(), a.phone(), a.line1(), a.line2(), a.city(), a.region(), a.postalCode(), a.country());
    }

    private static Address address(UserAddressRow r) {
        return new Address(
                r.receiverName, r.phone, r.country, r.region, r.city, r.addressLine1, r.addressLine2, r.postalCode);
    }

    private static AddressView view(UserAddressRow r) {
        return new AddressView(
                r.id,
                address(r),
                Boolean.TRUE.equals(r.verified),
                Boolean.TRUE.equals(r.isDefault),
                Boolean.TRUE.equals(r.isPoBox),
                Boolean.TRUE.equals(r.isMilitary),
                r.version);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String trim(String s) {
        return s == null ? null : s.trim();
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
