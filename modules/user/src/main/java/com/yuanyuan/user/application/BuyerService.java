package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.inventory.api.ShippingZoneQueryApi;
import com.yuanyuan.user.api.BuyerApi;
import com.yuanyuan.user.api.GeoRegionApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.AddressNormalizer;
import com.yuanyuan.user.domain.BuyerProfileRules;
import com.yuanyuan.user.domain.BuyerStatus;
import com.yuanyuan.user.domain.ChinaAddressRules;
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
import java.util.Objects;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class BuyerService implements BuyerApi {

    private static final Logger log = LoggerFactory.getLogger(BuyerService.class);
    static final int MAX_ADDRESSES = 20;
    /** user_address.receiver_name 与 address_line1 / 2 的列长。 */
    static final int RECEIVER_NAME_MAX = 128;

    static final int LINE_MAX = 255;
    private static final Pattern ZIP = Pattern.compile("^\\d{5}(-\\d{4})?$");
    private static final Pattern STATE = Pattern.compile("^[A-Z]{2}$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9 ()\\-]{10,20}$");

    private final UserMapper users;
    private final UserAddressMapper addresses;
    private final AddressVerifier verifier;
    private final ShippingZoneQueryApi zones;
    private final GeoRegionApi geo;
    private final BuyerAvatars avatars;
    private final Clock clock;
    /** 站点国家（启动时由环境后处理器写入 SiteContext，早于本 Bean 创建）；单测可直接指定。 */
    private final String siteCountry;

    @Autowired
    BuyerService(
            UserMapper users,
            UserAddressMapper addresses,
            AddressVerifier verifier,
            ShippingZoneQueryApi zones,
            GeoRegionApi geo,
            BuyerAvatars avatars,
            Clock clock) {
        this(users, addresses, verifier, zones, geo, avatars, clock, SiteContext.country());
    }

    /** 地址簿单测用：没有头像存储。 */
    BuyerService(
            UserMapper users,
            UserAddressMapper addresses,
            AddressVerifier verifier,
            ShippingZoneQueryApi zones,
            GeoRegionApi geo,
            Clock clock,
            String siteCountry) {
        this(users, addresses, verifier, zones, geo, null, clock, siteCountry);
    }

    BuyerService(
            UserMapper users,
            UserAddressMapper addresses,
            AddressVerifier verifier,
            ShippingZoneQueryApi zones,
            GeoRegionApi geo,
            BuyerAvatars avatars,
            Clock clock,
            String siteCountry) {
        this.users = users;
        this.addresses = addresses;
        this.verifier = verifier;
        this.zones = zones;
        this.geo = geo;
        this.avatars = avatars;
        this.clock = clock;
        this.siteCountry = siteCountry;
    }

    /** 美国站单测用：没有行政区划。 */
    BuyerService(
            UserMapper users,
            UserAddressMapper addresses,
            AddressVerifier verifier,
            ShippingZoneQueryApi zones,
            Clock clock) {
        this(users, addresses, verifier, zones, null, null, clock, SiteContext.country());
    }

    @Override
    public BuyerView getBuyer(long userId) {
        UserRow u = users.selectById(userId);
        if (u == null) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        return view(u, u.nickname, u.avatarUrl);
    }

    private static BuyerView view(UserRow u, String nickname, String avatarUrl) {
        return new BuyerView(u.id, u.email, nickname, u.status, BuyerProfileRules.maskPhone(u.phone), avatarUrl);
    }

    @Override
    public AvatarUpload createAvatarUpload(long userId, String contentType, long contentLength) {
        return avatars.createUpload(userId, contentType, contentLength);
    }

    @Override
    public BuyerView updateProfile(long userId, UpdateProfileCommand cmd) {
        String avatar =
                cmd == null || cmd.avatarUrl() == null ? null : cmd.avatarUrl().strip();
        // 只改头像时可以不传昵称（手机号注册的账号可能还没有昵称）
        boolean keepNickname = avatar != null && cmd.nickname() == null;
        String nickname = keepNickname ? null : checkedNickname(cmd == null ? null : cmd.nickname());
        UserRow u = users.selectById(userId);
        if (u == null || BuyerStatus.CLOSED.is(u.status)) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        String newNickname = keepNickname ? u.nickname : nickname;
        boolean sameAvatar = avatar == null || avatar.equals(u.avatarUrl == null ? "" : u.avatarUrl);
        String uploadKey = sameAvatar || avatar.isEmpty() ? null : avatar;
        String newAvatar = sameAvatar ? u.avatarUrl : uploadKey == null ? null : avatars.urlFor(userId, uploadKey);
        // 同一个 key 重复保存（请求重试）：地址相同，不再读取已删除的上传对象
        boolean avatarChanged = !Objects.equals(newAvatar, u.avatarUrl);
        if (!avatarChanged && Objects.equals(newNickname, u.nickname)) {
            return view(u, u.nickname, u.avatarUrl);
        }
        if (avatarChanged && uploadKey != null) {
            avatars.publish(userId, uploadKey);
        }
        // 条件更新：WHERE version = 读到的版本且未注销，影响 0 行即冲突（总纲 §11）
        int updated = users.update(
                null,
                new UpdateWrapper<UserRow>()
                        .eq("id", userId)
                        .eq("version", u.version)
                        .ne("status", BuyerStatus.CLOSED.name())
                        .set("nickname", newNickname)
                        .set(avatarChanged, "avatar_url", newAvatar)
                        .set("version", u.version + 1)
                        .set("updated_at", now()));
        if (updated == 0) {
            // 不删刚公开的对象：并发的另一次保存可能用了同一个 key，删掉会让已保存的头像失效
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        if (avatarChanged) {
            avatars.deletePublished(u.avatarUrl);
            if (uploadKey != null) {
                avatars.deleteUpload(uploadKey);
            }
        }
        return view(u, newNickname, newAvatar);
    }

    private static String checkedNickname(String raw) {
        String nickname = BuyerProfileRules.normalizeNickname(raw);
        BuyerProfileRules.check(nickname).ifPresent(p -> {
            throw new BizException(
                    UserError.USER_PROFILE_INVALID, MessageText.variant(UserError.USER_PROFILE_INVALID, p.variant()));
        });
        return nickname;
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
        Address a = validate(clean(cmd.address(), siteCountry));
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
        row.district = a.district();
        row.regionCode = a.regionCode();
        row.longitude = a.longitude();
        row.latitude = a.latitude();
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
        // 删除只打标记，地图位置不留（隐私政策承诺随地址一并删除；订单里有自己的快照）
        row.longitude = null;
        row.latitude = null;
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
        Address a = validate(clean(raw, siteCountry));
        if ("CN".equals(a.country())) {
            // 中国地址没有外部校验服务：按行政区划校验通过即可配送，标准化结果是补齐省市区名称后的地址（设计 §5.5，cn-#24）
            AddressVerifier.Verification local = classifyOnly(a);
            return new AddressVerifyResult(true, false, a, local.poBox(), false, null, List.of());
        }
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

    /**
     * 校验并返回规范化后的地址（中国地址按行政区划补齐省市区名称）。站点只收本国地址（{@link SiteContext#country()}）；美国地址的规则与
     * 文案不变，中国地址见 {@link #validateChina}。
     */
    private Address validate(Address a) {
        if (!siteCountry.equals(a.country())) {
            throw invalid(Map.of(
                    "country",
                    "CN".equals(siteCountry)
                            ? text("user.address.cn.country", "We currently ship within mainland China only.")
                            : "We currently ship within the United States only."));
        }
        if ("CN".equals(a.country())) {
            return validateChina(a);
        }
        validateUs(a);
        return a;
    }

    private Address validateChina(Address a) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (blank(a.receiverName())) {
            fields.put("receiverName", text("user.address.cn.receiverName", "Enter the recipient's name."));
        }
        if (!ChinaAddressRules.validMobile(a.phone())) {
            fields.put("phone", text("user.address.cn.phone", "Enter an 11-digit mainland China mobile number."));
        }
        if (blank(a.line1())) {
            fields.put("line1", text("user.address.cn.line1", "Enter the detailed address."));
        }
        tooLong(a, fields);
        if (!ChinaAddressRules.validPostalCode(a.postalCode())) {
            fields.put(
                    "postalCode",
                    text("user.address.cn.postalCode", "Enter a 6-digit postal code, or leave it empty."));
        }
        GeoRegionApi.RegionPath path = ChinaAddressRules.validRegionCode(a.regionCode()) && geo != null
                ? geo.path(a.regionCode()).orElse(null)
                : null;
        if (path == null || !path.leaf() || !path.enabled()) {
            fields.put("regionCode", text("user.address.cn.region", "Select a province, city and district."));
        }
        if (!ChinaAddressRules.validLocation(a.longitude(), a.latitude())) {
            fields.put("location", text("user.address.cn.location", "Pick the map location again."));
        }
        if (!fields.isEmpty()) {
            throw invalid(fields);
        }
        return new Address(
                a.receiverName(),
                a.phone(),
                "CN",
                path.province(),
                path.city(),
                a.line1(),
                a.line2(),
                blank(a.postalCode()) ? null : a.postalCode(),
                path.district(),
                path.code(),
                a.longitude(),
                a.latitude());
    }

    /** 超过 user_address 列长时报字段错误（cn-#75）；不拦会在写库时报数据过长，返回 500。 */
    private static void tooLong(Address a, Map<String, Object> fields) {
        putTooLong(fields, "receiverName", a.receiverName(), RECEIVER_NAME_MAX);
        putTooLong(fields, "line1", a.line1(), LINE_MAX);
        putTooLong(fields, "line2", a.line2(), LINE_MAX);
    }

    private static void putTooLong(Map<String, Object> fields, String field, String value, int max) {
        if (value != null && value.codePointCount(0, value.length()) > max) {
            fields.put(
                    field, text(MessageText.of("user.address.tooLong", max), "Use " + max + " characters or fewer."));
        }
    }

    /** 中国地址字段错误按请求语言（中国站为 zh-CN，cn-#43）；不在请求里（任务、单测）用英文基础文件。 */
    private static String text(String key, String fallback) {
        return text(MessageText.of(key), fallback);
    }

    private static String text(MessageText message, String fallback) {
        var ctx = LocaleContextHolder.getLocaleContext();
        java.util.Locale locale = ctx == null ? null : ctx.getLocale();
        return DefaultMessages.find(message, locale).orElse(fallback);
    }

    private static BizException invalid(Map<String, Object> fields) {
        return new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.of(CommonError.COMMON_INVALID_ARGUMENT),
                Map.of("fields", fields));
    }

    private void validateUs(Address a) {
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
        tooLong(a, fields);
        if (blank(a.city())) {
            fields.put("city", "Enter a city.");
        }
        if (blank(a.region()) || !STATE.matcher(a.region()).matches()) {
            fields.put("region", "Select a state.");
        }
        if (blank(a.postalCode()) || !ZIP.matcher(a.postalCode()).matches()) {
            fields.put("postalCode", "Enter a 5-digit ZIP code.");
        }
        if (!fields.containsKey("region") && !fields.containsKey("postalCode") && zipOutsideState(a)) {
            fields.put(
                    "postalCode",
                    DefaultMessages.find(MessageText.of("user.address.zipStateMismatch", a.region()))
                            .orElse("This ZIP code isn't in the selected state."));
        }
        if (!fields.isEmpty()) {
            throw invalid(fields);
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

    private static Address clean(Address a, String siteCountry) {
        if (a == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        String country = a.country() == null ? siteCountry : a.country().trim().toUpperCase();
        if ("CN".equals(country)) {
            // 省市区名称以区划代码为准（校验时由 geo_region 补齐），这里只规范手机号与代码
            return new Address(
                    trim(a.receiverName()),
                    ChinaAddressRules.normalizePhone(trim(a.phone())),
                    country,
                    trim(a.region()),
                    trim(a.city()),
                    trim(a.line1()),
                    blank(a.line2()) ? null : a.line2().trim(),
                    trim(a.postalCode()),
                    trim(a.district()),
                    trim(a.regionCode()),
                    ChinaAddressRules.coordinate(a.longitude()),
                    ChinaAddressRules.coordinate(a.latitude()));
        }
        // 美国地址：区县与区划代码一律为空
        return new Address(
                trim(a.receiverName()),
                trim(a.phone()),
                country,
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
                r.receiverName,
                r.phone,
                r.country,
                r.region,
                r.city,
                r.addressLine1,
                r.addressLine2,
                r.postalCode,
                r.district,
                r.regionCode,
                r.longitude,
                r.latitude);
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
