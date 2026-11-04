package com.yuanyuan.product.infrastructure.listing;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ListingSubmissionMapper extends BaseMapper<ListingSubmissionRow> {

    /** 商品巡检的发品指标（管理后台 #5，变更 iteration-5 #256）：按渠道汇总。 */
    class ClientStats {
        public String clientType;
        public long total;
        public long validationFailed;
        public long inReview;
        public long approved;
        public long rejected;
        public Long avgReviewMinutes;
    }

    class IssueStats {
        public String code;
        public String severity;
        public long hits;
    }

    @Select("""
            SELECT client_type,
                   COUNT(*) AS total,
                   SUM(status = 'VALIDATION_FAILED') AS validation_failed,
                   SUM(status = 'IN_REVIEW') AS in_review,
                   SUM(status IN ('APPROVED', 'PUBLISHED')) AS approved,
                   SUM(status = 'REJECTED') AS rejected,
                   ROUND(AVG(CASE WHEN reviewed_at IS NOT NULL THEN TIMESTAMPDIFF(MINUTE, created_at, reviewed_at) END)) AS avg_review_minutes
              FROM listing_submission
             WHERE created_at >= #{since}
             GROUP BY client_type
             ORDER BY client_type""")
    List<ClientStats> statsByClient(@Param("since") LocalDateTime since);

    /** 校验与驳回命中的规则，命中最多的在前（issues 是提交时的快照，规则改了不回算）。 */
    @Select("""
            SELECT jt.code, jt.severity, COUNT(*) AS hits
              FROM listing_submission s,
                   JSON_TABLE(s.issues, '$[*]' COLUMNS (
                       code VARCHAR(64) PATH '$.code',
                       severity VARCHAR(16) PATH '$.severity')) jt
             WHERE s.created_at >= #{since}
             GROUP BY jt.code, jt.severity
             ORDER BY hits DESC, jt.code
             LIMIT #{limit}""")
    List<IssueStats> topIssues(@Param("since") LocalDateTime since, @Param("limit") int limit);
}
