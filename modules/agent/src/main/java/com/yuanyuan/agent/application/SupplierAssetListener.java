package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.RegisterAssetCommand;
import com.yuanyuan.events.supply.SourceProductImported;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 货源图片入库即登记素材（平台 SPI 计划 G1，评审页 A8「货源图片入库时就记录来源与授权范围」）：订阅 {@link SourceProductImported}，
 * 每张图按地址幂等登记（来源 {@code SUPPLIER:<id>}，授权取供应商缺省，缺省只许站内，待定 G1-2）。重复导入不重复登记、不覆盖运营改过的授权。
 * 开关 agent.assets 不影响登记（关着也照收，打开即可用）。不合法的地址跳过并记 WARN（不打印地址）。
 */
@Component
class SupplierAssetListener {

    private static final Logger log = LoggerFactory.getLogger(SupplierAssetListener.class);

    private final AssetApi assets;

    SupplierAssetListener(AssetApi assets) {
        this.assets = assets;
    }

    @ApplicationModuleListener
    void on(SourceProductImported e) {
        int skipped = 0;
        for (String url : e.imageUrls()) {
            if (url == null || !AssetService.validUrl(url)) {
                skipped++;
                continue;
            }
            // 地址已预检；登记在本监听器的事务里（异常会让事务回滚，不能吞掉后继续）
            assets.register(new RegisterAssetCommand(
                    "IMAGE",
                    url,
                    null,
                    null,
                    null,
                    null,
                    AssetApi.SOURCE_SUPPLIER_PREFIX + e.supplierId(),
                    String.valueOf(e.sourceProductId()),
                    null,
                    null,
                    null,
                    null,
                    0L));
        }
        if (skipped > 0) {
            log.warn("skipped {} invalid supplier image url(s) for source product {}", skipped, e.sourceProductId());
        }
    }
}
