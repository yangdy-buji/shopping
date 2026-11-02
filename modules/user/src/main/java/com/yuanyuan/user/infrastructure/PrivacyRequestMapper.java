package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface PrivacyRequestMapper extends BaseMapper<PrivacyRequestRow> {

    /** 按 request_id 幂等：已存在时影响 0 行（INSERT IGNORE 先建行，避免先查后插的间隙锁死锁）。 */
    @Insert(
            "INSERT IGNORE INTO privacy_request (id, request_no, request_id, `type`, subject_user_id, subject_email_hash, "
                    + "subject_visitor_id, jurisdiction, channel, verification_status, status, received_at, due_at, completed_at, "
                    + "version, created_at, updated_at) VALUES (#{id}, #{requestNo}, #{requestId}, #{type}, #{subjectUserId}, "
                    + "#{subjectEmailHash}, #{subjectVisitorId}, #{jurisdiction}, #{channel}, #{verificationStatus}, #{status}, "
                    + "#{receivedAt}, #{dueAt}, #{completedAt}, 0, #{createdAt}, #{updatedAt})")
    int insertIgnore(PrivacyRequestRow row);
}
