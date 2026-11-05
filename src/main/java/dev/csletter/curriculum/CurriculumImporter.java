package dev.csletter.curriculum;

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
    public record Entry(UUID id,String category,String question,long sortOrder,List<String> sources) { }
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public CurriculumImporter(JdbcTemplate jdbc,ObjectMapper json) { this.jdbc=jdbc; this.json=json; }
    @Transactional
    public int importFile(Path path) throws java.io.IOException {
        if(Files.size(path)>65536) throw new IllegalArgumentException("Curriculum file must be at most 64 KiB");
        var entries=json.readerFor(Entry[].class).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).readValue(Files.readString(path));
        return importEntries(Arrays.asList((Entry[])entries));
    }
    @Transactional
    public int importEntries(List<Entry> entries) {
        if(entries.isEmpty() || entries.size()>100) throw new IllegalArgumentException("Import 1..100 topics");
        jdbc.queryForList("SELECT pg_advisory_xact_lock(739621087)");
        int added=0;
        for(var entry:entries) {
            if(entry.id()==null || entry.sources()==null || entry.sources().isEmpty() || entry.sources().size()>3
                    || new HashSet<>(entry.sources()).size()!=entry.sources().size()) throw new IllegalArgumentException("Topic ID and 1..3 unique official sources required");
            new Topic(entry.category(),entry.question(),entry.sortOrder());
            entry.sources().forEach(SourcePolicy::validate);
            var existing=jdbc.queryForList("SELECT category,question,sort_order FROM topics WHERE id=? FOR UPDATE",entry.id());
            if(!existing.isEmpty()) {
                var row=existing.getFirst();
                var sources=jdbc.queryForList("SELECT url FROM topic_sources WHERE topic_id=? AND fixture_key IS NULL",String.class,entry.id());
                if(!entry.category().equals(row.get("category")) || !entry.question().equals(row.get("question"))
                        || entry.sortOrder()!=((Number)row.get("sort_order")).longValue() || !new HashSet<>(sources).equals(new HashSet<>(entry.sources())))
                    throw new IllegalArgumentException("Existing topic differs; import only adds, never edits or reorders");
                continue;
            }
            jdbc.update("INSERT INTO topics(id,category,question,sort_order,status,created_at) VALUES(?,?,?,?,'PENDING',CURRENT_TIMESTAMP)",
                    entry.id(),entry.category(),entry.question(),entry.sortOrder());
            for(String url:entry.sources()) jdbc.update("INSERT INTO topic_sources(id,topic_id,url) VALUES(?,?,?)",UUID.randomUUID(),entry.id(),url);
            added++;
        }
        return added;
    }
}
