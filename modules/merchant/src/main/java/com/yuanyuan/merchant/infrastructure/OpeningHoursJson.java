package com.yuanyuan.merchant.infrastructure;

import com.yuanyuan.merchant.api.OpeningHours;
import com.yuanyuan.merchant.api.OpeningHours.Range;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 营业时间的库内 JSON：{@code {"weekly":{"MONDAY":[["09:00","18:00"]]},"closedDates":["2027-02-06"]}}。空列读作没有营业时间。
 */
public final class OpeningHoursJson {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private OpeningHoursJson() {}

    public static String write(OpeningHours h) {
        ObjectNode root = JSON.createObjectNode();
        ObjectNode weekly = root.putObject("weekly");
        h.weekly().forEach((day, ranges) -> {
            ArrayNode out = weekly.putArray(day.name());
            ranges.forEach(
                    r -> out.addArray().add(r.open().toString()).add(r.close().toString()));
        });
        ArrayNode closed = root.putArray("closedDates");
        h.closedDates().stream().sorted().forEach(d -> closed.add(d.toString()));
        return JSON.writeValueAsString(root);
    }

    public static OpeningHours read(String json) {
        if (json == null || json.isBlank()) {
            return OpeningHours.none();
        }
        JsonNode root = JSON.readTree(json);
        Map<DayOfWeek, List<Range>> weekly = new EnumMap<>(DayOfWeek.class);
        for (DayOfWeek day : DayOfWeek.values()) {
            List<Range> ranges = new ArrayList<>();
            for (JsonNode r : root.path("weekly").path(day.name())) {
                ranges.add(new Range(
                        LocalTime.parse(r.get(0).asString()),
                        LocalTime.parse(r.get(1).asString())));
            }
            weekly.put(day, ranges);
        }
        Set<LocalDate> closed = new HashSet<>();
        for (JsonNode d : root.path("closedDates")) {
            closed.add(LocalDate.parse(d.asString()));
        }
        return new OpeningHours(weekly, closed);
    }
}
