package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatReportApi;
import com.yuanyuan.chat.infrastructure.ChatReportRepository;
import com.yuanyuan.chat.infrastructure.ChatReportRepository.StatsRow;
import java.time.Instant;
import org.springframework.stereotype.Service;

@Service
class ChatReportService implements ChatReportApi {

    private final ChatReportRepository reports;

    ChatReportService(ChatReportRepository reports) {
        this.reports = reports;
    }

    @Override
    public ChatStats stats(Instant from, Instant to) {
        StatsRow r = reports.stats(ChatTime.utc(from), ChatTime.utc(to));
        return new ChatStats(
                r.sessions(),
                r.aiSessions(),
                r.aiAnswered(),
                r.aiResolved(),
                r.handedOff(),
                r.messagesLeft(),
                r.reviewFlagged(),
                r.reviewNoVerdict(),
                r.fixedReplies());
    }
}
