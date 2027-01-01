package com.yuanyuan.user.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** 买家资料与收货地址（调用方：web-buyer；交易取地址快照）。 */
public interface BuyerApi {

    BuyerView getBuyer(long userId);

    /**
     * 改资料（设计 BuyerApi.updateProfile；变更 iteration-5 #705）：昵称去首尾空白、合并连续空白，1–50 字符、不含控制 / 格式字符，
     * 不合规抛 USER_PROFILE_INVALID；与当前值相同不写库（幂等）；条件更新 WHERE version 且未注销。
     * 头像（cn-#160）：收 {@link #createAvatarUpload} 返回的 key，或原样传回当前头像地址（不变）；空串清空；其他地址抛
     * USER_PROFILE_INVALID.avatarInvalid。保存时读回上传的图片，重新编码后公开。返回更新后的资料。
     */
    BuyerView updateProfile(long userId, UpdateProfileCommand cmd);

    /**
     * 签发头像直传地址（cn-#160）：JPEG / PNG / WebP，不超过 2 MB。类型不支持抛 USER_AVATAR_TYPE_UNSUPPORTED（415），
     * 超限抛 USER_AVATAR_TOO_LARGE（413）。上传后把 key 交给 {@link #updateProfile} 才生效。
     */
    AvatarUpload createAvatarUpload(long userId, String contentType, long contentLength);

    /** @param headers 直传时要原样带上的请求头 */
    record AvatarUpload(String key, String uploadUrl, Instant expiresAt, Map<String, String> headers) {}

    List<AddressView> listAddresses(long userId);

    /** 新建或编辑；同一买家最多 20 个地址。verified 表示采用了 verifyAddress 返回的标准化结果。 */
    AddressView saveAddress(long userId, SaveAddressCommand cmd);

    void deleteAddress(long userId, long addressId);

    /** 交易下单时写入 receiver_snapshot（含标准化哈希与地址分类）。 */
    AddressSnapshot addressForOrder(long userId, long addressId);

    /** 经 channel-logistics 调 EasyPost 校验；渠道不可用时返回 deliverable = false 且 skipped = true，由前端提示买家自行核对。 */
    AddressVerifyResult verifyAddress(Address address);

    /**
     * 收货地址。美国站：region 为州代码，district / regionCode 为空。中国站（设计 §5.5，变更 cn-#6、cn-#24）：region 为省级名称、city 为
     * 地级名称、district 为区县名称，regionCode 为区县级 6 位行政区划代码（三级名称以 geo_region 为准）。原 8 参构造器保留。
     *
     * @param longitude 买家标的地图位置（gcj02，中国站选填，cn-#170）：同城即时配送按它算距离；每次保存以传入的为准，不传即清除
     * @param latitude 同上，与经度成对
     */
    record Address(
            String receiverName,
            String phone,
            String country,
            String region,
            String city,
            String line1,
            String line2,
            String postalCode,
            String district,
            String regionCode,
            BigDecimal longitude,
            BigDecimal latitude) {

        /** 没有地图位置的地址。 */
        public Address(
                String receiverName,
                String phone,
                String country,
                String region,
                String city,
                String line1,
                String line2,
                String postalCode,
                String district,
                String regionCode) {
            this(
                    receiverName,
                    phone,
                    country,
                    region,
                    city,
                    line1,
                    line2,
                    postalCode,
                    district,
                    regionCode,
                    null,
                    null);
        }

        /** 美国地址的形状：区县与区划代码为空。 */
        public Address(
                String receiverName,
                String phone,
                String country,
                String region,
                String city,
                String line1,
                String line2,
                String postalCode) {
            this(receiverName, phone, country, region, city, line1, line2, postalCode, null, null);
        }
    }

    /**
     * @param phoneMasked 掩码后的手机号（中国大陆 138****1234，其他号码只留末两位），没有手机号为 null；明文不出用户模块（cn-#56）
     * @param avatarUrl 头像公开地址，没有为 null（cn-#160）
     */
    record BuyerView(long userId, String email, String nickname, String status, String phoneMasked, String avatarUrl) {
        public BuyerView(long userId, String email, String nickname, String status, String phoneMasked) {
            this(userId, email, nickname, status, phoneMasked, null);
        }

        public BuyerView(long userId, String email, String nickname, String status) {
            this(userId, email, nickname, status, null, null);
        }
    }

    /**
     * @param nickname null 且同时改头像时昵称不变；只传 null 按空昵称拒绝
     * @param avatarUrl null 不变，空串清空，否则为上传得到的 key 或当前头像地址
     */
    record UpdateProfileCommand(String nickname, String avatarUrl) {}

    record SaveAddressCommand(Long addressId, Address address, boolean verified, boolean asDefault, Integer version) {}

    record AddressView(
            long id,
            Address address,
            boolean verified,
            boolean isDefault,
            boolean poBox,
            boolean military,
            int version) {}

    record AddressSnapshot(
            long addressId,
            Address address,
            String normalizedHash,
            boolean poBox,
            boolean military,
            Boolean residential) {}

    record AddressVerifyResult(
            boolean deliverable,
            boolean skipped,
            Address suggested,
            boolean poBox,
            boolean military,
            Boolean residential,
            List<String> messages) {}
}
