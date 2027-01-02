package dev.csletter.archive;

import dev.csletter.auth.UserPrincipal;
import java.util.*;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/me/letters")
public class LetterArchiveController {
    private final LetterArchiveService archive;

    public LetterArchiveController(LetterArchiveService archive) {
        this.archive = archive;
    }

    @GetMapping
    public ResponseEntity<List<LetterArchiveService.Summary>> list(@AuthenticationPrincipal UserPrincipal user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(archive.list(user.userId()));
    }

    @GetMapping("/{letterId}")
    public ResponseEntity<LetterArchiveService.Detail> detail(
            @AuthenticationPrincipal UserPrincipal user, @PathVariable UUID letterId) {
        return archive.detail(user.userId(), letterId)
                .map(detail ->
                        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(detail))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
