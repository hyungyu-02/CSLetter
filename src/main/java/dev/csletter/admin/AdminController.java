package dev.csletter.admin;

import dev.csletter.auth.UserPrincipal;
import dev.csletter.delivery.DispatchStore;
import dev.csletter.settings.RuntimeSettings;
import java.time.DayOfWeek;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** 관리자 API. 접근 제어는 SecurityConfig의 /api/admin/** 규칙(AdminAccess)이 맡습니다. */
@RestController
public class AdminController {
    private static final String API = "/api/admin";
    private final AdminQueries queries;
    private final AdminActions actions;

    public AdminController(AdminQueries queries, AdminActions actions) {
        this.queries = queries;
        this.actions = actions;
    }

    public record MemberSearch(String email, String state, int page) {}

    public record Weekdays(List<DayOfWeek> weekdays) {}

    public record DeleteMember(String email) {}

    public record NewTopic(String category, String question, Long sortOrder, List<String> sources) {}

    public record Move(long sortOrder) {}

    public record Revision(int baseRevision, String title, String markdown) {}

    public record Markdown(String markdown) {}

    public record Setting(Integer value) {}

    // ---- 조회 ----
    @GetMapping(API + "/overview")
    public Map<String, Object> overview() {
        return queries.overview();
    }

    @GetMapping(API + "/stats")
    public Map<String, Object> stats(@RequestParam(defaultValue = "30") int days) {
        return queries.stats(days);
    }
    /** 이메일 검색어가 URL과 접속 로그에 남지 않도록 POST 본문으로 받습니다. */
    @PostMapping(API + "/members/search")
    public Map<String, Object> members(@RequestBody MemberSearch search) {
        return queries.members(search.email(), search.state(), search.page());
    }

    @GetMapping(API + "/members/{id}")
    public Map<String, Object> member(@PathVariable UUID id) {
        return queries.member(id);
    }

    @GetMapping(API + "/topics")
    public Map<String, Object> topics(
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "") String status,
            @RequestParam(defaultValue = "") String category,
            @RequestParam(defaultValue = "0") int page) {
        return queries.topics(q, status, category, page);
    }

    @GetMapping(API + "/topics/{id}")
    public Map<String, Object> topic(@PathVariable UUID id) {
        return queries.topic(id);
    }

    @GetMapping(API + "/deliveries")
    public Map<String, Object> deliveries(
            @RequestParam(defaultValue = "") String state, @RequestParam(defaultValue = "0") int page) {
        return queries.deliveries(state, page);
    }

    @GetMapping(API + "/runs")
    public List<Map<String, Object>> runs() {
        return queries.runs();
    }

    @GetMapping(API + "/settings")
    public Map<String, Object> settings() {
        return queries.settings();
    }

    @GetMapping(API + "/audit")
    public Map<String, Object> audit(@RequestParam(defaultValue = "0") int page) {
        return queries.audit(page);
    }

    // ---- 조작 ----
    @PostMapping(API + "/members/{id}/pause")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void pause(@AuthenticationPrincipal UserPrincipal admin, @PathVariable UUID id) {
        actions.pauseMember(admin.userId(), id);
    }

    @PostMapping(API + "/members/{id}/resume")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resume(@AuthenticationPrincipal UserPrincipal admin, @PathVariable UUID id) {
        actions.resumeMember(admin.userId(), id);
    }

    @PostMapping(API + "/members/{id}/unblock")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unblock(@AuthenticationPrincipal UserPrincipal admin, @PathVariable UUID id) {
        actions.unblockMember(admin.userId(), id);
    }

    @PutMapping(API + "/members/{id}/weekdays")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void weekdays(
            @AuthenticationPrincipal UserPrincipal admin, @PathVariable UUID id, @RequestBody Weekdays body) {
        actions.changeWeekdays(admin.userId(), id, body.weekdays());
    }

    @DeleteMapping(API + "/members/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @AuthenticationPrincipal UserPrincipal admin, @PathVariable UUID id, @RequestBody DeleteMember body) {
        actions.deleteMember(admin.userId(), id, body.email());
    }

    @PostMapping(API + "/topics")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, UUID> addTopic(@AuthenticationPrincipal UserPrincipal admin, @RequestBody NewTopic body) {
        return Map.of(
                "id",
                actions.addTopic(admin.userId(), body.category(), body.question(), body.sortOrder(), body.sources()));
    }

    @PutMapping(API + "/topics/{id}/order")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void move(@AuthenticationPrincipal UserPrincipal admin, @PathVariable UUID id, @RequestBody Move body) {
        actions.moveTopic(admin.userId(), id, body.sortOrder());
    }

    @PostMapping(API + "/topics/{id}/archive")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void archive(@AuthenticationPrincipal UserPrincipal admin, @PathVariable UUID id) {
        actions.archiveTopic(admin.userId(), id);
    }

    @PostMapping(API + "/topics/{id}/generate")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void generate(@AuthenticationPrincipal UserPrincipal admin, @PathVariable UUID id) {
        actions.generateNow(admin.userId(), id);
    }

    @PostMapping(API + "/topics/{id}/revisions")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Integer> revise(
            @AuthenticationPrincipal UserPrincipal admin, @PathVariable UUID id, @RequestBody Revision body) {
        return Map.of(
                "revision",
                actions.reviseLetter(admin.userId(), id, body.baseRevision(), body.title(), body.markdown()));
    }

    @PostMapping(API + "/preview")
    public Map<String, String> preview(@RequestBody Markdown body) {
        return Map.of("html", actions.preview(body.markdown() == null ? "" : body.markdown()));
    }

    @PostMapping(API + "/deliveries/{id}/resend")
    public DispatchStore.DispatchInfo resend(@AuthenticationPrincipal UserPrincipal admin, @PathVariable UUID id) {
        return actions.resend(admin.userId(), id);
    }

    @PostMapping(API + "/jobs/{kind}/start")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void start(@AuthenticationPrincipal UserPrincipal admin, @PathVariable String kind) {
        actions.startToday(admin.userId(), kind);
    }

    @PutMapping(API + "/settings/{key}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void change(
            @AuthenticationPrincipal UserPrincipal admin,
            @PathVariable RuntimeSettings.Key key,
            @RequestBody Setting body) {
        actions.changeSetting(admin.userId(), key, body.value());
    }
}
