package dev.csletter.generation;

import java.net.*;
import java.util.*;
import org.apache.hc.client5.http.DnsResolver;

/**
 * 레터 근거로 인정하는 출처 정책입니다. 웹 검색 범위(OpenAI web_search allowed_domains), 조사 인용 검증,
 * 커리큘럼 seed URL, 원문 수집(SSRF 방어), 본문 링크 검증이 모두 이 목록 하나를 씁니다.
 *
 * <p>도메인은 하위 도메인까지 포함합니다(예: kernel.org → docs.kernel.org). OpenAI 검색 필터와 같은 규칙이라
 * 검색이 찾은 문서를 검증에서 거절하는 불일치가 없습니다. 그래서 운영 주체가 하나인 도메인만 넣습니다
 * (누구나 글을 올릴 수 있는 github.io·medium.com 같은 호스팅 도메인은 정확한 하위 도메인만 넣습니다).
 *
 * <p>선정 기준: 1차 자료(공식 문서·표준·매뉴얼), 원저자의 논문·글, 대학 강의·교재, 분야에서 기준으로 통하는 실무 저자.
 * 2차 요약(위키백과, 개인 블로그 일반, Q&A)은 넣지 않습니다. 정의·원리 주제(SOLID, 합의 알고리즘 등)는 공식 제품 문서에
 * 없어서, 원저자·대학 자료가 없으면 근거 부족(UNVERIFIABLE)으로 생성이 반복 실패했습니다(2026-12-17, SOLID 토픽).
 * OpenAI web_search는 이 크기(69개)의 필터를 받는 것을 확인했습니다.
 */
public class SourcePolicy implements DnsResolver {
    static final Map<String, List<String>> DOMAIN_GROUPS = groups(
            "언어·프레임워크 공식 문서",
                    List.of(
                            "docs.oracle.com",
                            "openjdk.org",
                            "jcp.org",
                            "jakarta.ee",
                            "spring.io",
                            "docs.jboss.org",
                            "hibernate.org",
                            "docs.gradle.org",
                            "maven.apache.org",
                            "junit.org"),
            "데이터베이스·메시징",
                    List.of(
                            "postgresql.org",
                            "dev.mysql.com",
                            "sqlite.org",
                            "redis.io",
                            "kafka.apache.org",
                            "rabbitmq.com"),
            "컨테이너·클라우드·웹 서버",
                    List.of(
                            "docs.docker.com",
                            "kubernetes.io",
                            "helm.sh",
                            "docs.aws.amazon.com",
                            "cloud.google.com",
                            "learn.microsoft.com",
                            "nginx.org",
                            "httpd.apache.org"),
            "관측성·배포 도구",
                    List.of(
                            "opentelemetry.io",
                            "prometheus.io",
                            "grafana.com",
                            "developer.hashicorp.com",
                            "docs.github.com",
                            "git-scm.com",
                            "docs.gitlab.com"),
            "표준·보안",
                    List.of(
                            "developer.mozilla.org",
                            "rfc-editor.org",
                            "datatracker.ietf.org",
                            "w3.org",
                            "whatwg.org",
                            "owasp.org",
                            "csrc.nist.gov",
                            "nvlpubs.nist.gov",
                            "oauth.net",
                            "openid.net"),
            "운영체제·시스템 매뉴얼", List.of("man7.org", "kernel.org", "pubs.opengroup.org", "gnu.org", "lwn.net"),
            "대학 강의·교재",
                    List.of(
                            "pages.cs.wisc.edu",
                            "cs.cmu.edu",
                            "pdos.csail.mit.edu",
                            "ocw.mit.edu",
                            "web.stanford.edu",
                            "cs.stanford.edu",
                            "people.eecs.berkeley.edu",
                            "cs.cornell.edu",
                            "cs.princeton.edu",
                            "cs.utexas.edu"),
            "논문·원저자",
                    List.of(
                            "usenix.org",
                            "research.google",
                            "sre.google",
                            "lamport.azurewebsites.net",
                            "raft.github.io",
                            "queue.acm.org",
                            "arxiv.org"),
            "기준이 되는 실무 저자",
                    List.of(
                            "martinfowler.com",
                            "refactoring.com",
                            "blog.cleancoder.com",
                            "use-the-index-luke.com",
                            "jepsen.io",
                            "brendangregg.com"));
    /** 정렬된 전체 도메인 목록(검색 필터에 그대로 넘깁니다). */
    public static final List<String> DOMAINS =
            DOMAIN_GROUPS.values().stream().flatMap(List::stream).sorted().toList();

    private static Map<String, List<String>> groups(Object... pairs) {
        var map = new LinkedHashMap<String, List<String>>();
        for (int i = 0; i < pairs.length; i += 2) {
            @SuppressWarnings("unchecked")
            var domains = (List<String>) pairs[i + 1];
            map.put((String) pairs[i], domains);
        }
        if (map.values().stream().flatMap(List::stream).distinct().count()
                != map.values().stream().mapToLong(List::size).sum())
            throw new IllegalStateException("duplicate source domain");
        return Collections.unmodifiableMap(map);
    }

    /** host가 허용 도메인 자체이거나 그 하위 도메인이면 true. 대소문자·끝 점은 정규화하지 않고 거절합니다. */
    public static boolean allowedHost(String host) {
        if (host == null || host.isEmpty() || !host.equals(host.toLowerCase(Locale.ROOT)) || host.endsWith("."))
            return false;
        for (String domain : DOMAINS) if (host.equals(domain) || host.endsWith("." + domain)) return true;
        return false;
    }

    public static URI validate(String value) {
        try {
            URI uri = URI.create(value);
            if (value.length() > 2000
                    || !"https".equals(uri.getScheme())
                    || !allowedHost(uri.getHost())
                    || uri.getRawUserInfo() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || value.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException();
            return uri;
        } catch (Exception exception) {
            throw new GenerationFailure("UNTRUSTED_SOURCE_URL", false);
        }
    }

    public static boolean publicAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) return false;
        byte[] b = address.getAddress();
        int a = b[0] & 255, c = b[1] & 255;
        if (b.length == 16)
            return (a & 0xe0) == 0x20
                    && !(a == 0x20 && c == 0x01 && (b[2] & 255) == 0x0d && (b[3] & 255) == 0xb8)
                    && !(a == 0x20 && c == 0x02)
                    && !(a == 0x20 && c == 0x01 && b[2] == 0 && b[3] == 0);
        return a != 0
                && a != 127
                && a != 10
                && a < 224
                && !(a == 100 && c >= 64 && c <= 127)
                && !(a == 169 && c == 254)
                && !(a == 172 && c >= 16 && c <= 31)
                && !(a == 192 && (c == 168 || c == 0 || c == 2))
                && !(a == 198 && (c == 18 || c == 19 || c == 51))
                && !(a == 203 && c == 0);
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        if (!allowedHost(host)) throw new UnknownHostException("Source host denied");
        InetAddress[] addresses = InetAddress.getAllByName(host);
        for (var address : addresses)
            if (!publicAddress(address)) throw new UnknownHostException("Source address denied");
        return addresses;
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
        if (!allowedHost(host)) throw new UnknownHostException("Source host denied");
        return host;
    }
}
