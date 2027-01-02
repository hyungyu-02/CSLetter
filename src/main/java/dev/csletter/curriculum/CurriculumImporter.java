package dev.csletter.curriculum;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import dev.csletter.generation.SourcePolicy;
import java.nio.file.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 운영자가 검토한 소량 JSON을 한 트랜잭션으로 추가합니다. 공개 API·콘텐츠 승인 기능은 아닙니다. */
@Service
public class CurriculumImporter {
    public record Entry(UUID id, String category, String question, long sortOrder, List<String> sources) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public CurriculumImporter(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional
    public int importFile(Path path) throws java.io.IOException {
        byte[] bytes;
        try (var input = Files.newInputStream(path)) {
            bytes = input.readNBytes(65537);
        }
        if (bytes.length > 65536) throw new IllegalArgumentException("Curriculum file must be at most 64 KiB");
        Entry[] entries = json.readerFor(Entry[].class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .readValue(bytes);
        return importEntries(entries == null ? null : Arrays.asList(entries));
    }

    @Transactional
    public int importEntries(List<Entry> entries) {
        if (entries == null || entries.isEmpty() || entries.size() > 100)
            throw new IllegalArgumentException("Import 1..100 topics");
        var ids = new HashSet<UUID>();
        var orders = new HashSet<Long>();
        // 같은 파일의 중복을 no-op으로 삼지 않고, 쓰기 전에 전체 입력을 검증합니다.
        for (var entry : entries) {
            if (entry == null
                    || entry.id() == null
                    || !ids.add(entry.id())
                    || !orders.add(entry.sortOrder())
                    || entry.sources() == null
                    || entry.sources().isEmpty()
                    || entry.sources().size() > 3
                    || new HashSet<>(entry.sources()).size() != entry.sources().size())
                throw new IllegalArgumentException("Unique topic IDs/orders and 1..3 unique official sources required");
            new Topic(entry.category(), entry.question(), entry.sortOrder());
            entry.sources().forEach(SourcePolicy::validate);
        }
        jdbc.queryForList("SELECT pg_advisory_xact_lock(739621087)");
        int added = 0;
        for (var entry : entries) {
            var existing = jdbc.queryForList(
                    "SELECT category,question,sort_order FROM topics WHERE id=? FOR UPDATE", entry.id());
            if (!existing.isEmpty()) {
                var row = existing.getFirst();
                var sources =
                        jdbc.queryForList("SELECT url FROM topic_sources WHERE topic_id=?", String.class, entry.id());
                if (!entry.category().equals(row.get("category"))
                        || !entry.question().equals(row.get("question"))
                        || entry.sortOrder() != ((Number) row.get("sort_order")).longValue()
                        || !new HashSet<>(sources).equals(new HashSet<>(entry.sources()))
                        || jdbc.queryForObject(
                                        "SELECT count(*) FROM topic_sources WHERE topic_id=? AND fixture_key IS NOT NULL",
                                        Integer.class,
                                        entry.id())
                                > 0)
                    throw new IllegalArgumentException(
                            "Existing topic differs; import only adds, never edits or reorders");
                continue;
            }
            jdbc.update(
                    "INSERT INTO topics(id,category,question,sort_order,status,created_at) VALUES(?,?,?,?,'PENDING',CURRENT_TIMESTAMP)",
                    entry.id(),
                    entry.category(),
                    entry.question(),
                    entry.sortOrder());
            for (String url : entry.sources())
                jdbc.update(
                        "INSERT INTO topic_sources(id,topic_id,url) VALUES(?,?,?)", UUID.randomUUID(), entry.id(), url);
            added++;
        }
        return added;
    }
}
