package com.yuanyuan.selection.application.sources;

import com.yuanyuan.selection.domain.DedupKeys;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.trend.ComplianceClass;
import com.yuanyuan.spi.trend.Evidence;
import com.yuanyuan.spi.trend.InboundPayload;
import com.yuanyuan.spi.trend.InboundPort;
import com.yuanyuan.spi.trend.MetricType;
import com.yuanyuan.spi.trend.QuotaModel;
import com.yuanyuan.spi.trend.SignalKind;
import com.yuanyuan.spi.trend.SourceCapability;
import com.yuanyuan.spi.trend.TextGuards;
import com.yuanyuan.spi.trend.TrendReasons;
import com.yuanyuan.spi.trend.TrendSignal;
import com.yuanyuan.spi.trend.TrendSourceProfile;
import com.yuanyuan.spi.trend.TrendSourceProvider;
import com.yuanyuan.spi.trend.Window;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 人工热度来源（平台默认提供方，code {@value #CODE}；平台 SPI 计划 X1 步骤 6）：运营输入的关键词 / 链接、Agent-Reach 调研结果。只有导入端口，
 * 合规 OPERATOR_IMPORT（不参与定时调度）。CSV 每行 {@code 关键词,链接,备注}（双引号可包含逗号），首行可以是表头；去重键
 * {@code sha256(归一关键词|链接)}，同一载荷两次解析结果相同。关键词为空或像个人信息、链接不是 https 的行丢弃（{@link #lastRejected()}）。
 */
@Component
public class ManualTrendSource implements TrendSourceProvider {

    public static final String CODE = "manual";
    static final int MAX_ROWS = 500;

    static final TrendSourceProfile PROFILE = new TrendSourceProfile(
            EnumSet.of(SourceCapability.INBOUND, SourceCapability.PRODUCT_HINTS),
            Set.of(SignalKind.KEYWORD, SignalKind.PRODUCT_MENTION),
            Set.of(MetricType.MENTIONS),
            Set.of("US"),
            ComplianceClass.OPERATOR_IMPORT,
            Duration.ofDays(1),
            QuotaModel.unmetered(),
            Duration.ofDays(90),
            false);

    private final Inbound inbound = new Inbound();
    private final ThreadLocal<int[]> last = ThreadLocal.withInitial(() -> new int[2]);

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "Operator import", "1.0", PROFILE.capabilityNames());
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        return HealthStatus.up(ctx.clock().instant());
    }

    @Override
    public TrendSourceProfile profile() {
        return PROFILE;
    }

    @Override
    public Optional<InboundPort> inbound() {
        return Optional.of(inbound);
    }

    /** 本线程上一次解析的数据行数（不含表头与空行）。 */
    public int lastRows() {
        return last.get()[0];
    }

    /** 本线程上一次解析丢弃的行数。 */
    public int lastRejected() {
        return last.get()[1];
    }

    private final class Inbound implements InboundPort {
        @Override
        public List<TrendSignal> parse(CallContext ctx, InboundPayload payload) {
            if (!InboundPayload.CSV.equals(payload.contentType())) {
                throw SpiException.invalidRequest(TrendReasons.INBOUND_INVALID, "manual import accepts text/csv only");
            }
            List<List<String>> rows = Csv.parse(payload.body());
            if (!rows.isEmpty()
                    && !rows.getFirst().isEmpty()
                    && rows.getFirst().getFirst().equalsIgnoreCase("keyword")) {
                rows = rows.subList(1, rows.size());
            }
            if (rows.size() > MAX_ROWS) {
                throw SpiException.invalidRequest(TrendReasons.INBOUND_INVALID, "at most " + MAX_ROWS + " rows");
            }
            Window window = Window.ending(payload.receivedAt(), Duration.ofDays(1));
            Map<String, TrendSignal> out = new LinkedHashMap<>();
            int bad = 0;
            int data = 0;
            for (List<String> r : rows) {
                String keyword = r.isEmpty() ? "" : r.get(0).strip();
                String link = r.size() > 1 ? r.get(1).strip() : "";
                String note = r.size() > 2 ? r.get(2).strip() : "";
                if (keyword.isEmpty() && link.isEmpty() && note.isEmpty()) {
                    continue;
                }
                data++;
                if (keyword.isEmpty()
                        || keyword.length() > TrendSignal.MAX_SUBJECT
                        || TextGuards.looksLikePii(keyword)
                        || (!link.isEmpty() && !https(link))) {
                    bad++;
                    continue;
                }
                List<Evidence> evidence = link.isEmpty()
                        ? List.of()
                        : List.of(new Evidence(link, "", host(link), TextGuards.dropIfPii(note)));
                String key = DedupKeys.of("man", DedupKeys.normalize(keyword), link);
                out.putIfAbsent(
                        key,
                        new TrendSignal(
                                "",
                                key,
                                link.isEmpty() ? SignalKind.KEYWORD : SignalKind.PRODUCT_MENTION,
                                keyword,
                                Optional.empty(),
                                Optional.empty(),
                                MetricType.MENTIONS,
                                1,
                                Optional.empty(),
                                evidence,
                                "US",
                                payload.receivedAt(),
                                window));
            }
            last.set(new int[] {data, bad});
            return new ArrayList<>(out.values());
        }
    }

    static boolean https(String link) {
        try {
            URI u = URI.create(link);
            return "https".equalsIgnoreCase(u.getScheme()) && u.getHost() != null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String host(String link) {
        try {
            String h = URI.create(link).getHost();
            return h == null ? "" : h;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /** 最小 CSV：逗号分隔、双引号包裹（"" 转义）、CRLF / LF 换行。 */
    static final class Csv {
        static List<List<String>> parse(String text) {
            List<List<String>> rows = new ArrayList<>();
            List<String> row = new ArrayList<>();
            StringBuilder cell = new StringBuilder();
            boolean quoted = false;
            String s = text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n');
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (quoted) {
                    if (c == '"' && i + 1 < s.length() && s.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else if (c == '"') {
                        quoted = false;
                    } else {
                        cell.append(c);
                    }
                } else if (c == '"') {
                    quoted = true;
                } else if (c == ',') {
                    row.add(cell.toString());
                    cell.setLength(0);
                } else if (c == '\n') {
                    row.add(cell.toString());
                    cell.setLength(0);
                    rows.add(row);
                    row = new ArrayList<>();
                } else {
                    cell.append(c);
                }
            }
            if (!cell.isEmpty() || !row.isEmpty()) {
                row.add(cell.toString());
                rows.add(row);
            }
            return rows;
        }
    }
}
