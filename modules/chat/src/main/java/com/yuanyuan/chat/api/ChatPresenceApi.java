package com.yuanyuan.chat.api;

import java.time.Instant;
import java.util.List;

/** 坐席在线状态与接待时间（设计 22-B2B 贸易站 §6.2）。是否有人工以真实在线为准，接待时间只用于展示。 */
public interface ChatPresenceApi {

    /** 切换状态，同时算一次心跳。 */
    Presence setStatus(long agentId, ChatPresenceStatus status);

    /** 后台页面每 30 秒一次；不改状态。没有切换过状态的按 OFFLINE。 */
    Presence heartbeat(long agentId);

    Presence presence(long agentId);

    /**
     * 页面关闭：不改手动状态，只把心跳提前到快过期（约 35 秒后按离线）。刷新页面或还开着别的标签页时，下一次心跳（30 秒一次）随即恢复。
     */
    void leave(long agentId);

    /** 此刻在线或暂离的坐席。 */
    List<Presence> active();

    /** 有真实在线（不含暂离）的坐席。 */
    boolean humanOnline();

    /** 展示用的接待时间；没配置为 null。 */
    BusinessHoursView businessHours();

    /** 后台设置：version 用于乐观锁，不一致抛 CHAT_CONFLICT；hours 为 null 表示不展示。返回新版本号。 */
    int saveBusinessHours(BusinessHoursSetting hours, int version, long operatorId);

    Settings settings();

    /**
     * @param status 有效状态（心跳超时为 OFFLINE）
     * @param serving 正在接待的会话数
     */
    record Presence(long agentId, ChatPresenceStatus status, int serving, int capacity, Instant heartbeatAt) {

        public boolean available() {
            return status == ChatPresenceStatus.ONLINE && serving < capacity;
        }
    }

    /** @param day MON…SUN；open、close 为 HH:mm，open 早于 close */
    record DayHours(String day, String open, String close) {}

    /** @param nextOpenAt 现在不在接待时间内时的下次开始时间；在接待时间内或 60 天内没有为 null */
    record BusinessHoursView(String timezone, List<DayHours> days, Instant nextOpenAt) {}

    /** @param holidays 不接待的日期 yyyy-MM-dd（按 timezone） */
    record BusinessHoursSetting(String timezone, List<DayHours> days, List<String> holidays) {

        public BusinessHoursSetting {
            days = days == null ? List.of() : List.copyOf(days);
            holidays = holidays == null ? List.of() : List.copyOf(holidays);
        }
    }

    record Settings(BusinessHoursSetting hours, int version) {}
}
