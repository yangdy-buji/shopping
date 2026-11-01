package com.yuanyuan.product.application.listing;

import com.yuanyuan.product.domain.listing.ValidationLookups.ImageCheck;

/** 图片可用性检查（抓取、解码、尺寸、主图白底）。生产实现按 URL 抓取并防 SSRF；上传图片（uploadId）待上传接口上线后接入。 */
public interface ListingImageInspector {

    ImageCheck inspectUrl(String url);

    /** 预签名上传尚未上线：一期默认实现对任何 uploadId 返回“不存在”。 */
    ImageCheck inspectUpload(long sellerId, String uploadId);
}
