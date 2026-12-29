package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.fulfillment.api.PickupApi.PickupPlace;
import com.yuanyuan.merchant.api.MerchantApi.StorePlace;
import com.yuanyuan.merchant.api.MerchantApi.StoreView;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** 门店地图位置与照片的买家展示值（变更 cn-#151）：照片 key 换成公开地址；没配对象存储时不带照片。 */
@Component
class StorePlaces {

    private final ObjectProvider<ObjectStorage> storage;

    StorePlaces(ObjectProvider<ObjectStorage> storage) {
        this.storage = storage;
    }

    PickupPlace of(StoreView store) {
        StorePlace p = store.pickup().place();
        ObjectStorage st = storage.getIfAvailable();
        return new PickupPlace(
                p.longitude() == null ? null : p.longitude().toPlainString(),
                p.latitude() == null ? null : p.latitude().toPlainString(),
                st == null
                        ? List.of()
                        : p.photoKeys().stream().map(st::publicUrl).toList());
    }
}
