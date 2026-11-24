package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.domain.SiteImages;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 图片对象 key → 内容哈希与真实类型（进程内，最多 {@value #MAX} 条），内容没变的发布不用重新下载全部图片。
 *
 * <p>公开前缀的 key 要么按内容寻址，要么是上传签发时的新 id——后者在签名有效期（10 分钟）内还能被同一个上传方覆盖写，
 * 之后不再变。所以第一次见到要隔 {@code settle}（缺省 30 分钟）以上再看一次、内容没变才当作不变；在那之前每次都重新读。
 */
@Component
class SiteMediaCache {

    static final int MAX = 5000;

    /** @param siteKey 快照里的图片 key：media/{sha256}.{ext} */
    record Item(String sha256, String siteKey, SiteImages.Type type) {}

    private record Seen(Item item, Instant firstSeen, boolean settled) {}

    private final Clock clock;
    private final Duration settle;
    private final Map<String, Seen> entries = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Seen> eldest) {
            return size() > MAX;
        }
    };

    SiteMediaCache(Clock clock, @Value("${shop.b2b.media-settle:PT30M}") Duration settle) {
        this.clock = clock;
        this.settle = settle;
    }

    /** inspect 失败（抛异常）不缓存。 */
    Item get(String objectKey, Function<String, Item> inspect) {
        Optional<Seen> known = lookup(objectKey);
        if (known.isPresent() && known.get().settled()) {
            return known.get().item();
        }
        Item now = inspect.apply(objectKey);
        Instant at = clock.instant();
        boolean same = known.isPresent() && known.get().item().equals(now);
        Instant first = same ? known.get().firstSeen() : at;
        boolean settled = same && !first.plus(settle).isAfter(at);
        synchronized (entries) {
            entries.put(objectKey, new Seen(now, first, settled));
        }
        return now;
    }

    /** 内容与缓存对不上时丢掉。 */
    void forget(String objectKey) {
        synchronized (entries) {
            entries.remove(objectKey);
        }
    }

    private Optional<Seen> lookup(String objectKey) {
        synchronized (entries) {
            return Optional.ofNullable(entries.get(objectKey));
        }
    }
}
