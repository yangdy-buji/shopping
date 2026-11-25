package com.yuanyuan.chat.api;

/** 坐席在线状态（员工手动切换；心跳超时按 OFFLINE）。 */
public enum ChatPresenceStatus {
    ONLINE,
    AWAY,
    OFFLINE
}
