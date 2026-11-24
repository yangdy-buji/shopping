package com.yuanyuan.b2b.api;

/** 一张展示图：对象存储的 key（公开前缀下的 jpg / jpeg / png / webp）与双语替代文本。顺序即展示顺序，第一张为首图。 */
public record MediaItem(String objectKey, Bilingual alt) {

    public MediaItem {
        alt = ListingContent.text(alt);
    }
}
