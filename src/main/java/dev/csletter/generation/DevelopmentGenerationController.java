package dev.csletter.generation;

import dev.csletter.auth.UserPrincipal;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.*;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("(local | test) & !prod")
public class DevelopmentGenerationController {
    private final DevelopmentGenerationFixture fixture;
    private final LetterGenerationService generation;
    private final GenerationStore store;

    public DevelopmentGenerationController(
            DevelopmentGenerationFixture fixture, LetterGenerationService generation, GenerationStore store) {
        this.fixture = fixture;
        this.generation = generation;
        this.store = store;
    }

    @GetMapping("/dev/generation")
    public ResponseEntity<Resource> page() {
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(new ClassPathResource("generation/dev.html"));
    }

    @GetMapping("/dev/generation.js")
    public ResponseEntity<Resource> script() {
        return ResponseEntity.ok()
                .contentType(MediaType.valueOf("text/javascript"))
                .body(new ClassPathResource("generation/dev.js"));
    }

    @GetMapping("/dev/generation.css")
    public ResponseEntity<Resource> styles() {
        return ResponseEntity.ok()
                .contentType(MediaType.valueOf("text/css"))
                .body(new ClassPathResource("generation/dev.css"));
    }

    @PostMapping("/api/dev/generation/fixture")
    public List<UUID> fixture(@AuthenticationPrincipal UserPrincipal user) {
        return fixture.create(user);
    }

    @PostMapping("/api/dev/generation/topics/{id}")
    public Map<String, Object> generate(@AuthenticationPrincipal UserPrincipal user, @PathVariable UUID id) {
        fixture.require(user, id);
        return generation.generate(id);
    }

    @PostMapping("/api/dev/generation/next")
    public Map<String, Object> next(@AuthenticationPrincipal UserPrincipal user) {
        fixture.require(user, null);
        // 본인 개발 Fixture 범위의 다음 미작성 Topic만 고릅니다. 일반 커리큘럼은 수정하지 않습니다.
        var next = store.nextTopic(fixture.ids());
        if (next.isEmpty()) throw new GenerationFailure("NO_READY_DEVELOPMENT_TOPIC", false);
        return generation.generate(next.get());
    }

    @GetMapping("/api/dev/generation/topics/{id}")
    public Map<String, Object> status(@AuthenticationPrincipal UserPrincipal user, @PathVariable UUID id) {
        fixture.require(user, id);
        return store.view(id);
    }

    @GetMapping("/api/dev/generation/topics/{id}/revision")
    public Map<String, Object> revision(@AuthenticationPrincipal UserPrincipal user, @PathVariable UUID id) {
        fixture.require(user, id);
        return store.revision(id);
    }
}
