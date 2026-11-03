package com.yuanyuan.product.application.listing;

import com.yuanyuan.product.domain.listing.ValidationLookups.ImageCheck;

/** 图片可用性检查（抓取、解码、尺寸、主图白底）。生产实现按 URL 抓取并防 SSRF；上传图片（uploadId）从对象存储读回检查。 */
public interface ListingImageInspector {

    ImageCheck inspectUrl(String url);

    /** 上传图片（POST /open/listing/v1/uploads 签发）：只认签发给该卖家的 uploadId，不存在或不是图片返回失败（变更 iteration-4 #384）。 */
    ImageCheck inspectUpload(long sellerId, String uploadId);
}
