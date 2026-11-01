package com.yuanyuan.common.id;

/**
 * 主键生成（总纲 §11：BIGINT 雪花 id）。MyBatis-Plus 的 {@code IdType.ASSIGN_ID} 用的是同一个实现；
 * 需要在入库前拿到 id 的场景（如先发事件再落库的单据号映射）直接注入本接口。
 * 实现保证多实例不重复：worker id 由数据库租约分配，租约失效后拒绝发号。
 */
public interface IdGenerator {
    long nextId();
}
