package dev.csletter.admin;

import static dev.csletter.admin.AdminQueries.PAGE;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import java.sql.Timestamp;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

final class AdminRows {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    AdminRows(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    List<String> strings(String sql, Object... args) {
        return jdbc.queryForList(sql, String.class, args);
    }

    Map<String, Object> page(String select, String count, String order, int page, List<Object> args) {
        if (page < 0 || page > 100_000) throw new IllegalArgumentException("Invalid page");
        var paged = new ArrayList<>(args);
        paged.add(PAGE);
        paged.add((long) page * PAGE);
        var result = new LinkedHashMap<String, Object>();
        result.put("items", rows(select + " ORDER BY " + order + " LIMIT ? OFFSET ?", paged.toArray()));
        result.put("total", jdbc.queryForObject(count, Long.class, args.toArray()));
        result.put("page", page);
        result.put("size", PAGE);
        return result;
    }

    Map<String, Object> row(String sql, Object... args) {
        return rows(sql, args).getFirst();
    }

    /** 열 이름은 camelCase로, 시각·JSONB는 응답에 바로 쓸 수 있는 형식으로 바꿉니다. */
    List<Map<String, Object>> rows(String sql, Object... args) {
        return jdbc.query(
                sql,
                (rs, index) -> {
                    var meta = rs.getMetaData();
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= meta.getColumnCount(); i++)
                        row.put(
                                camel(meta.getColumnLabel(i)),
                                meta.getColumnTypeName(i).equals("jsonb")
                                        ? tree(rs.getString(i))
                                        : value(rs.getObject(i)));
                    return row;
                },
                args);
    }

    private static Object value(Object raw) {
        if (raw instanceof Timestamp at) return at.toInstant();
        if (raw instanceof java.sql.Date date) return date.toLocalDate();
        return raw;
    }

    private JsonNode tree(String stored) {
        try {
            return stored == null ? null : json.readTree(stored);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid stored JSON");
        }
    }

    private static String camel(String name) {
        var result = new StringBuilder();
        for (String part : name.split("_"))
            result.append(result.isEmpty() ? part : Character.toUpperCase(part.charAt(0)) + part.substring(1));
        return result.toString();
    }
}
