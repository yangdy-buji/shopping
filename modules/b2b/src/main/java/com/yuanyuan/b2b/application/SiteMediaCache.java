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
 * 图片对象 key → 内容哈希与真实类型（进程内，条数上限可配，缺省 {@value #MAX} 条），内容没变的发布不用重新下载全部图片。
 *
 * <p>公开前缀的 key 要么按内容寻址，要么是上传签发时的新 id——后者在签名有效期（10 分钟）内还能被同一个上传方覆盖写，
 * 之后不再变。所以第一次见到要隔 {@code settle}（缺省 30 分钟）以上再看一次、内容没变才当作不变；在那之前每次都重新读。
 */
@Component
class SiteMediaCache {

    /** 缺省条数上限；可配 {@code shop.b2b.media-cache-max}（变更 iteration-5 #837）。 */
    static final int MAX = 20000;

    /** @param siteKey 快照里的图片 key：media/{sha256}.{ext} */
    record Item(String sha256, String siteKey, SiteImages.Type type) {}

    private record Seen(Item item, Instant firstSeen, boolean settled) {}

    private final Clock clock;
    private final Duration settle;
    private final Map<String, Seen> entries = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Seen> eldest) {
            return size() > max;
        }
    };

    private final int max;

    SiteMediaCache(Clock clock, Duration settle) {
        this(clock, settle, MAX);
    }

    /**
     * @param max 条数上限。站点图片数超过它时，每次发布按顺序把全部图片过一遍，最早的不断被挤掉，等于缓存全部失效、每次都重新下载；
     *     所以上限要大于站点图片总数（每条约几百字节，两万条约十几 MB）。
     */
    @org.springframework.beans.factory.annotation.Autowired
    SiteMediaCache(
            Clock clock,
            @Value("${shop.b2b.media-settle:PT30M}") Duration settle,
            @Value("${shop.b2b.media-cache-max:20000}") int max) {
        this.clock = clock;
        this.settle = settle;
        this.max = Math.max(1, max);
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
