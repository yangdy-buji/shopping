package com.yuanyuan.spi.publish;

import java.net.URI;
import java.util.Objects;

/**
 * 帖子里的一个媒体：公开 https 地址（平台从这里抓取并存到平台本身，引流页避坑「媒体上传到平台本身」）。
 *
 * @param url 公开地址（https；测试与本地模拟服务可为 http）
 * @param type 图片或视频
 * @param ratio 比例（可空 = 不确定）
 * @param altText 替代文字（可空）
 */
public record MediaItem(String url, Type type, AspectRatio ratio, String altText) {

    public enum Type {
        IMAGE,
        VIDEO
    }

    public MediaItem {
        Objects.requireNonNull(url, "url");
        Objects.requireNonNull(type, "type");
        URI u = URI.create(url);
        if (u.getScheme() == null
                || !(u.getScheme().equals("https") || u.getScheme().equals("http"))
                || u.getHost() == null) {
            throw new IllegalArgumentException("media url must be an absolute http(s) URL");
        }
        altText = altText == null ? "" : altText;
    }

    public static MediaItem image(String url, AspectRatio ratio) {
        return new MediaItem(url, Type.IMAGE, ratio, "");
    }
}
