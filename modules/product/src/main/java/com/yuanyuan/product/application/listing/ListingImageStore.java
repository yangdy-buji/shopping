package com.yuanyuan.product.application.listing;

import java.util.Optional;

/**
 * 把发品文档中的外部图片转存到平台对象存储（设计“公网访问与发布 / 安全”：抓取后转存到平台存储）。
 * 在提交事务之外调用（网络 I/O）；对象 key 由内容 sha256 决定，重复转存同一图片幂等。
 */
public interface ListingImageStore {

    /** 抓取并转存；返回平台公开地址。抓取失败或不是可接受的图片时为空。 */
    Optional<String> rehost(String externalUrl);

    /** 上传图片（uploadId，按卖家解析）转存到公开前缀；返回平台公开地址，不存在或已被替换为空（变更 iteration-4 #384）。 */
    default Optional<String> rehostUpload(long sellerId, String uploadId) {
        return Optional.empty();
    }
}
