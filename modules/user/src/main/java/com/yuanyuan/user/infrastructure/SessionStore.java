package com.yuanyuan.user.infrastructure;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Component;

/**
 * 服务端会话（Spring Session + Redis，按主体名建索引）的查询与删除：会话列表只显示仍有效的会话；
 * 远程登出、员工停用或改角色时立即删除。没有会话仓库（如不含 Web 的模块测试）时为空操作。
 */
@Component
public class SessionStore {

    private final ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> repository;

    public SessionStore(ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> repository) {
        this.repository = repository;
    }

    public Set<String> liveSessionIds(String principalName) {
        FindByIndexNameSessionRepository<? extends Session> repo = repository.getIfAvailable();
        if (repo == null) {
            return Set.of();
        }
        Map<String, ? extends Session> sessions = repo.findByPrincipalName(principalName);
        return sessions.keySet();
    }

    /** 会话里的身份；会话不存在、已过期或没有登录为空。只读，不续期。 */
    public Optional<SessionPrincipal> principal(String sessionId) {
        FindByIndexNameSessionRepository<? extends Session> repo = repository.getIfAvailable();
        Session s = repo == null ? null : repo.findById(sessionId);
        return s == null ? Optional.empty() : Optional.ofNullable(s.getAttribute(Auth.PRINCIPAL_ATTR));
    }

    public void delete(String sessionId) {
        FindByIndexNameSessionRepository<? extends Session> repo = repository.getIfAvailable();
        if (repo != null) {
            repo.deleteById(sessionId);
        }
    }

    public void deleteAll(String principalName) {
        for (String id : liveSessionIds(principalName)) {
            delete(id);
        }
    }
}
