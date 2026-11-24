package com.yuanyuan.b2b.domain;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * 站点桶（R2）。key 都相对环境前缀（latest.json、snapshots/…、media/…），实现负责加前缀。失败抛 {@link SiteStorageException}
 * （不含地址与密钥）。不要在数据库事务里调用。
 */
public interface SiteStorage {

    /** 读回的上限；写之前也要先满足它。 */
    long MAX_OBJECT_BYTES = 20L * 1024 * 1024;

    /** 配好了没有；没配时其余方法都抛异常。 */
    boolean available();

    /** 加上环境前缀的完整 key。 */
    String fullKey(String key);

    /** 已存在就不写（按内容寻址的对象用）；bytes 只在要写时取。返回是否写了。 */
    boolean putIfAbsent(String key, String contentType, Supplier<byte[]> bytes);

    void put(String key, String contentType, byte[] bytes);

    Optional<byte[]> get(String key);
}
