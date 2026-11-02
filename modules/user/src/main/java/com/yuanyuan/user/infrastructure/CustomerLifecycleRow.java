package com.yuanyuan.user.infrastructure;

import java.time.LocalDateTime;

/** customer_lifecycle 的查询投影。 */
public class CustomerLifecycleRow {
    public Long userId;
    public String stage;
    public LocalDateTime firstPaidAt;
    public LocalDateTime lastPaidAt;
    public Integer paidOrderCount;
}
