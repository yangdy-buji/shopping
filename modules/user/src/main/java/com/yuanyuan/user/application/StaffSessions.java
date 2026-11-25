package com.yuanyuan.user.application;

import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.StaffSessionQuery;
import com.yuanyuan.user.infrastructure.SessionStore;
import java.time.Clock;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** {@link StaffSessionQuery} 的实现。 */
@Service
class StaffSessions implements StaffSessionQuery {

    private final SessionStore store;
    private final Clock clock;

    StaffSessions(SessionStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    @Override
    public Optional<SessionPrincipal> find(String sessionId) {
        return store.principal(sessionId)
                .filter(SessionPrincipal::isAdmin)
                .filter(p -> p.absoluteExpiresAt().isAfter(clock.instant()));
    }
}
