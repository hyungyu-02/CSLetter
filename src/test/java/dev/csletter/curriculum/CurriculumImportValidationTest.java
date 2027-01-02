package dev.csletter.curriculum;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** 입력 오류는 DB에 접근하기 전에 거부합니다. 실제 저장은 MvpIntegrationTest가 다룹니다. */
class CurriculumImportValidationTest {
    @TempDir
    Path directory;

    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final CurriculumImporter importer = new CurriculumImporter(jdbc, new ObjectMapper());

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "[null]", "[] {}", "[{\"id\":null,\"id\":null}]", "[{\"sortOrder\":1000.5}]"})
    void malformedManifestNeverReachesDatabase(String content) throws Exception {
        Path path = directory.resolve("invalid.json");
        Files.writeString(path, content);
        assertThatThrownBy(() -> importer.importFile(path))
                .isInstanceOfAny(IllegalArgumentException.class, java.io.IOException.class);
        verifyNoInteractions(jdbc);
    }

    @Test
    void oversizeManifestIsRejectedBeforeParsingOrDatabase() throws Exception {
        Path path = directory.resolve("large.json");
        Files.writeString(path, " ".repeat(65537));
        assertThatThrownBy(() -> importer.importFile(path))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("64 KiB");
        verifyNoInteractions(jdbc);
    }

    @Test
    void duplicateIdsInOneBatchAreRejectedRatherThanTreatedAsReplay() {
        var entry = entry(UUID.randomUUID(), 1000);
        assertThatThrownBy(() -> importer.importEntries(List.of(entry, entry)))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(jdbc);
    }

    @Test
    void duplicateOrdersAreRejectedBeforePartialWrites() {
        assertThatThrownBy(() ->
                        importer.importEntries(List.of(entry(UUID.randomUUID(), 1000), entry(UUID.randomUUID(), 1000))))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(jdbc);
    }

    private CurriculumImporter.Entry entry(UUID id, long order) {
        return new CurriculumImporter.Entry(id, "Java", "Deque 질문", order, List.of("https://docs.oracle.com/a"));
    }
}
