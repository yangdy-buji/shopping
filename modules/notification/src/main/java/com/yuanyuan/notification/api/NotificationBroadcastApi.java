package com.yuanyuan.notification.api;

import java.time.Instant;
import java.util.List;

/** 分批告知的进度（管理后台 #15“发送日志”页，变更 iteration-5 #525）。 */
public interface NotificationBroadcastApi {

    List<BroadcastView> listRecent(int limit);

    /** @param status RUNNING / DONE */
    record BroadcastView(
            String id,
            String templateCode,
            String slug,
            int versionNo,
            String status,
            int sentCount,
            int failedCount,
            Instant effectiveAt,
            Instant createdAt,
            Instant updatedAt) {}
}
