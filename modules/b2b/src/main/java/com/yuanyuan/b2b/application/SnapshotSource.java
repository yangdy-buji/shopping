package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.CategoryRepository.CategoryRow;
import com.yuanyuan.b2b.infrastructure.KbRepository.PublishedRow;
import com.yuanyuan.b2b.infrastructure.ListingRepository.ListingRow;
import com.yuanyuan.b2b.infrastructure.ListingRepository.MediaRow;
import com.yuanyuan.b2b.infrastructure.ListingRepository.ProductRel;
import com.yuanyuan.b2b.infrastructure.RedirectRepository.RedirectRow;
import com.yuanyuan.product.api.ProductStatus;
import java.util.List;
import java.util.Map;

/**
 * 构建快照要的全部数据，同一个一致性读里取的（{@link SnapshotReader}）。
 *
 * @param generation 同一时刻的变更计数（b2b_publish_request.generation），发布成功后按它清待发布标记
 * @param forced 同一时刻有没有强制发布
 * @param productStatuses 产品库里查不到的不在其中
 */
record SnapshotSource(
        long generation,
        boolean forced,
        List<CategoryRow> categories,
        List<ListingRow> listings,
        List<ProductRel> productRels,
        Map<Long, ProductStatus> productStatuses,
        List<MediaRow> media,
        List<PublishedRow> kb,
        List<RedirectRow> redirects) {}
