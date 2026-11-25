package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatError;
import com.yuanyuan.chat.api.ChatPresenceApi;
import com.yuanyuan.chat.api.ChatPresenceStatus;
import com.yuanyuan.chat.domain.ChatBusinessHours;
import com.yuanyuan.chat.infrastructure.ChatPresenceRepository;
import com.yuanyuan.chat.infrastructure.ChatPresenceRepository.PresenceRow;
import com.yuanyuan.chat.infrastructure.ChatPresenceRepository.SettingRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 坐席在线状态：有效状态 = 手动状态，心跳超时按离线。 */
@Service
class ChatPresenceService implements ChatPresenceApi {

    private static final Logger log = LoggerFactory.getLogger(ChatPresenceService.class);

    /** 断开这么久后再有心跳，要坐席重新手动切到在线（前一天没下线，第二天打开页面不能自动变在线）。 */
    private static final Duration RESUME_WINDOW = Duration.ofMinutes(30);

    /** 页面关闭后还算在线的时间：比一次心跳间隔（30 秒）略长，刷新与多标签页不会闪成离线。 */
    private static final Duration LEAVE_GRACE = Duration.ofSeconds(35);

    private final ChatPresenceRepository repo;
    private final ChatSettings settings;
    private final ChatTime time;
    private final Clock clock;

    ChatPresenceService(ChatPresenceRepository repo, ChatSettings settings, ChatTime time, Clock clock) {
        this.repo = repo;
        this.settings = settings;
        this.time = time;
        this.clock = clock;
    }

    @Override
    @Transactional
    public Presence setStatus(long agentId, ChatPresenceStatus status) {
        if (status == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        repo.setStatus(agentId, status.name(), time.now());
        return presence(agentId);
    }

    @Override
    @Transactional
    public Presence heartbeat(long agentId) {
        LocalDateTime now = time.now();
        repo.find(agentId).ifPresent(p -> {
            if (p.heartbeatAt().isBefore(now.minus(RESUME_WINDOW))) {
                repo.setStatus(agentId, ChatPresenceStatus.OFFLINE.name(), now);
            } else {
                repo.heartbeat(agentId, now);
            }
        });
        return presence(agentId);
    }

    @Override
    @Transactional
    public void leave(long agentId) {
        LocalDateTime now = time.now();
        LocalDateTime nearlyDead = now.minus(settings.heartbeatTimeout()).plus(LEAVE_GRACE);
        repo.expire(agentId, nearlyDead.isAfter(now) ? now : nearlyDead, now);
    }

    @Override
    public Presence presence(long agentId) {
        LocalDateTime alive = aliveAfter();
        return repo.find(agentId)
                .map(p -> view(p, alive))
                .orElseGet(() -> new Presence(agentId, ChatPresenceStatus.OFFLINE, 0, settings.agentCapacity(), null));
    }

    @Override
    public List<Presence> active() {
        LocalDateTime alive = aliveAfter();
        return repo.active(alive).stream().map(p -> view(p, alive)).toList();
    }

    @Override
    public boolean humanOnline() {
        return repo.anyOnline(aliveAfter());
    }

    /** 有在线且未满的坐席。 */
    boolean anyAvailable() {
        return active().stream().anyMatch(Presence::available);
    }

    void lock(long agentId) {
        repo.lock(agentId);
    }

    // ---------------------------------------------------------------- 接待时间

    @Override
    public BusinessHoursView businessHours() {
        BusinessHoursSetting s = read(repo.setting());
        if (s == null || !ChatBusinessHours.valid(s)) {
            return null;
        }
        return new BusinessHoursView(s.timezone(), s.days(), ChatBusinessHours.nextOpenAt(s, clock.instant()));
    }

    @Override
    @Transactional
    public int saveBusinessHours(BusinessHoursSetting hours, int version, long operatorId) {
        if (hours != null && !ChatBusinessHours.valid(hours)) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        String json = hours == null ? null : ChatViews.JSON.writeValueAsString(hours);
        if (repo.saveSetting(json, version, operatorId, time.now()) == 0) {
            throw new BizException(ChatError.CHAT_CONFLICT);
        }
        return version + 1;
    }

    @Override
    public Settings settings() {
        SettingRow row = repo.setting();
        return new Settings(read(row), row.version());
    }

    private static BusinessHoursSetting read(SettingRow row) {
        if (row.businessHours() == null) {
            return null;
        }
        try {
            return ChatViews.JSON.readValue(row.businessHours(), BusinessHoursSetting.class);
        } catch (RuntimeException e) {
            log.warn("chat business hours not readable: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    private LocalDateTime aliveAfter() {
        return time.now().minus(settings.heartbeatTimeout());
    }

    private Presence view(PresenceRow p, LocalDateTime alive) {
        ChatPresenceStatus status =
                p.heartbeatAt().isAfter(alive) ? ChatPresenceStatus.valueOf(p.status()) : ChatPresenceStatus.OFFLINE;
        return new Presence(
                p.agentId(), status, p.serving(), settings.agentCapacity(), ChatTime.instant(p.heartbeatAt()));
    }
}
