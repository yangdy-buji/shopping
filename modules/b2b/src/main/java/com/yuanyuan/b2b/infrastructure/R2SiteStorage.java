package com.yuanyuan.b2b.infrastructure;

import com.yuanyuan.b2b.domain.SiteStorage;
import com.yuanyuan.b2b.domain.SiteStorageException;
import com.yuanyuan.common.storage.ObjectStorage;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 站点桶（Cloudflare R2，S3 协议）。自己持有一个 S3 客户端，不作为 ObjectStorage bean 暴露（平台只有一个），也不动桶策略。
 * 媒体按内容寻址，先查后写重复也只是写同样的内容。
 */
final class R2SiteStorage implements SiteStorage {

    /** 快照最大字节数（读回时的上限）。 */
    private static final long MAX_BYTES = 20L * 1024 * 1024;

    private final ObjectStorage s3;
    private final String prefix;

    R2SiteStorage(ObjectStorage s3, String prefix) {
        this.s3 = s3;
        this.prefix = prefix;
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public String fullKey(String key) {
        return prefix + key;
    }

    @Override
    public boolean putIfAbsent(String key, String contentType, Supplier<byte[]> bytes) {
        if (call("exists", () -> s3.exists(fullKey(key)))) {
            return false;
        }
        put(key, contentType, bytes.get());
        return true;
    }

    @Override
    public void put(String key, String contentType, byte[] bytes) {
        call("put", () -> {
            s3.put(fullKey(key), contentType, bytes);
            return Boolean.TRUE;
        });
    }

    @Override
    public Optional<byte[]> get(String key) {
        return call("get", () -> s3.get(fullKey(key), MAX_BYTES));
    }

    /** 只给冒烟测试清理用。 */
    void delete(String key) {
        call("delete", () -> {
            s3.delete(fullKey(key));
            return Boolean.TRUE;
        });
    }

    private static <T> T call(String op, Supplier<T> work) {
        try {
            return work.get();
        } catch (RuntimeException e) {
            // 原异常的消息里有端点与请求信息，只留类别（与 HTTP 状态）
            String status = e instanceof software.amazon.awssdk.awscore.exception.AwsServiceException a
                    ? " " + a.statusCode()
                    : "";
            throw new SiteStorageException(op + " " + e.getClass().getSimpleName() + status);
        }
    }
}
