package dev.csletter.generation;

import static dev.csletter.generation.GenerationData.*;
import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.InetAddress;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.mock.env.MockEnvironment;

class GenerationValidationTest {
    static final String URL = DevelopmentGenerationFixture.SOURCE;
    final Context context = new Context(
            "Deque 질문",
            "Java·JVM",
            List.of(new Source(UUID.randomUUID(), URL, "Deque", "공식 자료", Instant.EPOCH, "LIVE")),
            GenerationJson.parse("[]"));
    final LetterValidator validator = new LetterValidator();

    Draft valid() {
        var provider = new FakeLlmProvider(new ObjectMapper().findAndRegisterModules());
        var writer = new LetterWriter(
                provider,
                new GenerationProperties(null, null, null, null, null, null, 0, 0),
                new ObjectMapper().findAndRegisterModules());
        return GenerationJson.draft(
                GenerationJson.parse(provider.complete(writer.request(context)).text()));
    }

    @Test
    void validIndependentMarkdownWithCodePasses() {
        assertThat(validator.validate(context, valid())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{} {}", "{\"x\":1,\"x\":2}", "```json {} ```", "null trailing"})
    void malformedJsonIsRejected(String value) {
        assertThatThrownBy(() -> GenerationJson.parse(value)).isInstanceOf(GenerationFailure.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "[]",
                "{\"title\":1,\"markdown\":\"x\",\"source_urls\":[\"https://docs.oracle.com/a\"]}",
                "{\"title\":\"x\",\"markdown\":\"x\",\"source_urls\":[]}",
                "{\"title\":\"x\",\"markdown\":\"x\",\"source_urls\":[\"a\",\"a\"]}",
                "{\"title\":\"x\",\"markdown\":\"x\",\"source_urls\":[\"a\"],\"extra\":true}"
            })
    void writerSchemaRejectsUnexpectedFieldsTypesAndDuplicates(String value) {
        assertThatThrownBy(() -> GenerationJson.draft(GenerationJson.parse(value)))
                .isInstanceOf(GenerationFailure.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"passed\":true,\"issues\":[{\"type\":\"FACTUAL_ERROR\",\"description\":\"x\"}]}",
                "{\"passed\":false,\"issues\":[]}",
                "{\"passed\":\"true\",\"issues\":[]}",
                "{\"passed\":false,\"issues\":[{\"type\":\"UNKNOWN\",\"description\":\"x\"}]}",
                "{\"passed\":false,\"issues\":[{\"type\":\"UNVERIFIABLE\",\"description\":\"\"}]}"
            })
    void invalidReviewerCannotAuthorizePublishing(String value) {
        assertThatThrownBy(() -> GenerationJson.review(GenerationJson.parse(value)))
                .isInstanceOf(GenerationFailure.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "<script>alert(1)</script>",
                "<b>원문 HTML</b>",
                "[위험](javascript:alert)",
                "[새 출처](https://docs.spring.io/not-collected)",
                "![외부 이미지](https://docs.oracle.com/image.png)",
                "\n```java\nunclosed"
            })
    void unsafeMarkdownIsBlocked(String appendix) {
        var d = valid();
        assertThat(validator.validate(context, new Draft(d.title(), d.markdown() + "\n" + appendix, d.sourceUrls())))
                .isNotEmpty();
    }

    @Test
    void titleLengthLanguageStructureAndMissingSourcesAreChecked() {
        var d = valid();
        assertThat(validator.validate(context, new Draft("다른 질문", d.markdown(), d.sourceUrls())))
                .extracting(Issue::type)
                .contains("TITLE");
        assertThat(validator.validate(context, new Draft(d.title(), "x", d.sourceUrls())))
                .extracting(Issue::type)
                .contains("LENGTH", "LANGUAGE", "STRUCTURE");
        assertThat(validator.validate(context, new Draft(d.title(), "가".repeat(12001), d.sourceUrls())))
                .extracting(Issue::type)
                .contains("LENGTH");
        assertThat(validator.validate(
                        new Context(context.question(), context.category(), List.of(), context.feedback()), d))
                .extracting(Issue::type)
                .contains("NO_SOURCE", "CITATION");
    }

    @Test
    void lengthSectionsAndFollowUpCountFollowTheWriterPrompt() {
        var d = valid();
        java.util.function.Function<String, List<String>> types =
                body -> validator.validate(context, new Draft(d.title(), body, d.sourceUrls())).stream()
                        .map(Issue::type)
                        .toList();
        String padding = "가".repeat(LetterValidator.MAX_LENGTH - d.markdown().length() - 2);
        assertThat(types.apply(d.markdown() + "\n\n" + padding)).isEmpty();
        assertThat(types.apply(d.markdown() + "\n\n" + padding + "가")).containsExactly("LENGTH");
        assertThat(types.apply(d.markdown().replace("## 동작 원리", "## 내부 동작"))).containsExactly("STRUCTURE");
        assertThat(types.apply(d.markdown() + "\n## 마무리\n요약")).containsExactly("STRUCTURE");
        assertThat(types.apply(d.markdown().replaceFirst("### Q\\. ", "Q. "))).containsExactly("FOLLOW_UP");
        assertThat(types.apply(d.markdown().replace("## 동작 원리", "## 동작 원리\n### 세부 흐름")))
                .isEmpty();
    }

    @Test
    void internalPipelinePhrasesLeakingToReadersAreRejected() {
        var d = valid();
        for (String leak : new String[] {
            "제공된 문서만으로 모든 구현을 알 수는 없습니다.", "제공된 조사 결과에 따르면 그렇습니다.", "주어진 근거로는 확인되지 않습니다.", "조사 요약에 따르면 그렇습니다."
        })
            assertThat(validator.validate(context, new Draft(d.title(), d.markdown() + "\n\n" + leak, d.sourceUrls())))
                    .extracting(Issue::type)
                    .contains("META");
        assertThat(validator.validate(
                        context,
                        new Draft(
                                d.title(),
                                d.markdown() + "\n\nJava SE 21 명세 기준으로 설명합니다. 서버가 제공하는 API입니다.",
                                d.sourceUrls())))
                .isEmpty();
    }

    @Test
    void unclosedOrMismatchedFenceFailsWhileNestedFenceTextIsSafe() {
        var d = valid();
        assertThat(validator.validate(
                        context, new Draft(d.title(), d.markdown() + "\n~~~~java\nx\n~~~", d.sourceUrls())))
                .extracting(Issue::type)
                .contains("MARKDOWN");
        assertThat(validator.validate(
                        context, new Draft(d.title(), d.markdown() + "\n````text\n```\n````", d.sourceUrls())))
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://docs.oracle.com/a",
                "https://127.0.0.1/",
                "https://docs.oracle.com.evil.test/",
                "https://evil.test/",
                "https://docs.oracle.com@evil.test/",
                "https://user@docs.oracle.com/",
                "https://docs.oracle.com:8443/a",
                "https://docs.oracle.com/a?url=http://127.0.0.1",
                "https://docs.oracle.com/a#anchor",
                "file:///etc/passwd",
                "https://evilcs.cmu.edu/a",
                "https://cs.cmu.edu.evil.test/a",
                "https://DOCS.ORACLE.COM/a",
                "https://man7.org./a",
                "https://user.github.io/a",
                "https://en.wikipedia.org/wiki/SOLID"
            })
    void sourceUrlPolicyRejectsUntrustedEndpoints(String url) {
        assertThatThrownBy(() -> SourcePolicy.validate(url)).isInstanceOf(GenerationFailure.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://www.cs.cmu.edu/~wing/publications/LiskovWing94.pdf",
                "https://docs.kernel.org/scheduler/sched-design-CFS.html",
                "https://www.postgresql.org/docs/17/mvcc.html",
                "https://docs.spring.io/spring-framework/reference/",
                "https://raft.github.io/raft.pdf",
                "https://lamport.azurewebsites.net/pubs/paxos-simple.pdf",
                "https://cheatsheetseries.owasp.org/cheatsheets/Session_Management_Cheat_Sheet.html"
            })
    void primaryAndAcademicSourcesIncludingSubdomainsPass(String url) {
        assertThat(SourcePolicy.validate(url).toString()).isEqualTo(url);
    }

    @Test
    void domainListIsSortedUniqueAndCoversCurriculumSeeds() {
        assertThat(SourcePolicy.DOMAINS).isSorted().doesNotHaveDuplicates().hasSizeLessThanOrEqualTo(100);
        for (String host : List.of(
                "docs.oracle.com",
                "openjdk.org",
                "docs.spring.io",
                "www.postgresql.org",
                "docs.docker.com",
                "kubernetes.io",
                "docs.aws.amazon.com",
                "developer.mozilla.org",
                "www.rfc-editor.org",
                "datatracker.ietf.org",
                "redis.io",
                "docs.kernel.org",
                "www.kernel.org",
                "man7.org",
                "pubs.opengroup.org",
                "pages.cs.wisc.edu"))
            assertThat(SourcePolicy.allowedHost(host)).as(host).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "0.0.0.0",
                "10.1.2.3",
                "127.0.0.1",
                "169.254.169.254",
                "172.16.0.1",
                "192.168.0.1",
                "100.64.0.1",
                "198.18.0.1",
                "224.0.0.1",
                "::1",
                "fc00::1",
                "fe80::1",
                "2001:db8::1",
                "2002::1"
            })
    void dnsPolicyRejectsPrivateAndSpecialAddresses(String ip) throws Exception {
        assertThat(SourcePolicy.publicAddress(InetAddress.getByName(ip))).isFalse();
    }

    @Test
    void publicAddressesAndExactOfficialHttpsHostPass() throws Exception {
        assertThat(SourcePolicy.publicAddress(InetAddress.getByName("8.8.8.8"))).isTrue();
        assertThat(SourcePolicy.publicAddress(InetAddress.getByName("2606:4700::1111")))
                .isTrue();
        assertThat(SourcePolicy.validate(URL).getHost()).isEqualTo("docs.oracle.com");
        assertThatThrownBy(() -> new SourcePolicy().resolve("localhost"))
                .isInstanceOf(java.net.UnknownHostException.class);
    }

    @Test
    void fakeProviderRequiresDevelopmentProfileAndOpenAiRequiresExplicitConfiguration() {
        var cfg = new GenerationConfig();
        var fake = new GenerationProperties("fake", "", "", "", null, null, 0, 0);
        assertThatThrownBy(() -> cfg.llmProvider(
                        fake,
                        new MockEnvironment().withProperty("spring.profiles.active", "prod"),
                        new ObjectMapper().findAndRegisterModules(),
                        org.mockito.Mockito.mock(LlmCallBudget.class)))
                .isInstanceOf(IllegalArgumentException.class);
        var env = new MockEnvironment();
        env.setActiveProfiles("local");
        assertThat(cfg.llmProvider(
                                fake,
                                env,
                                new ObjectMapper().findAndRegisterModules(),
                                org.mockito.Mockito.mock(LlmCallBudget.class))
                        .name())
                .isEqualTo("fake");
        env.setActiveProfiles("prod");
        assertThatThrownBy(() -> cfg.llmProvider(
                        new GenerationProperties("openai", "", "", "", null, null, 0, 0),
                        env,
                        new ObjectMapper().findAndRegisterModules(),
                        org.mockito.Mockito.mock(LlmCallBudget.class)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void configurationAndProviderRecordsDoNotRevealSensitivePayloads() {
        assertThat(new GenerationProperties("openai", "secret-value", "writer", "reviewer", null, null, 0, 0)
                        .toString())
                .doesNotContain("secret-value");
        var request = new LlmProvider.Request(
                "WRITER", "model", "writer-v1", "system secret", "private source", GenerationJson.schema("WRITER"));
        assertThat(request.toString()).doesNotContain("private source", "system secret");
    }

    @Test
    void productionNeverRegistersDevelopmentGenerationBeansEvenWithLocalTestEnabled() {
        try (var ctx = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            ctx.getEnvironment().setActiveProfiles("prod", "local", "test");
            ctx.register(DevelopmentGenerationController.class, DevelopmentGenerationFixture.class);
            ctx.refresh();
            assertThat(ctx.getBeansOfType(DevelopmentGenerationController.class))
                    .isEmpty();
            assertThat(ctx.getBeansOfType(DevelopmentGenerationFixture.class)).isEmpty();
        }
    }

    @Test
    void promptRolesAndAvailableVersionsAreValidated() {
        assertThatThrownBy(() -> new GenerationProperties("fake", "", "", "", "reviewer-v1", "writer-v1", 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        var env = new MockEnvironment();
        env.setActiveProfiles("local");
        assertThatThrownBy(() -> new GenerationConfig()
                        .llmProvider(
                                new GenerationProperties("fake", "", "", "", "writer-v99", "reviewer-v1", 0, 0),
                                env,
                                new ObjectMapper(),
                                org.mockito.Mockito.mock(LlmCallBudget.class)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fixtureCannotPretendToFetchUnknownReference() {
        assertThatThrownBy(() -> new FixtureSourceRetriever(Clock.systemUTC())
                        .retrieve(new SourceRef(UUID.randomUUID(), "https://docs.spring.io/a", null)))
                .isInstanceOf(GenerationFailure.class);
    }
}
