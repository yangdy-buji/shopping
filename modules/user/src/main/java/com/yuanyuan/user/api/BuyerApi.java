package com.yuanyuan.user.api;

import java.util.List;

/** 买家资料与收货地址（调用方：web-buyer；交易取地址快照）。 */
public interface BuyerApi {

    BuyerView getBuyer(long userId);

    List<AddressView> listAddresses(long userId);

    /** 新建或编辑；同一买家最多 20 个地址。verified 表示采用了 verifyAddress 返回的标准化结果。 */
    AddressView saveAddress(long userId, SaveAddressCommand cmd);

    void deleteAddress(long userId, long addressId);

    /** 交易下单时写入 receiver_snapshot（含标准化哈希与地址分类）。 */
    AddressSnapshot addressForOrder(long userId, long addressId);

    /** 经 channel-logistics 调 EasyPost 校验；渠道不可用时返回 deliverable = false 且 skipped = true，由前端提示买家自行核对。 */
    AddressVerifyResult verifyAddress(Address address);

    record Address(
            String receiverName,
            String phone,
            String country,
            String region,
            String city,
            String line1,
            String line2,
            String postalCode) {}

    record BuyerView(long userId, String email, String nickname, String status) {}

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
