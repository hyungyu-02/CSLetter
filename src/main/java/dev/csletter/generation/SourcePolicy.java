package dev.csletter.generation;

import java.net.*;
import java.util.*;
import org.apache.hc.client5.http.DnsResolver;

/** 공식 호스트만 허용하고, 연결 순간 해석한 모든 IP가 공개 주소인지 검사합니다. */
public class SourcePolicy implements DnsResolver {
    public static final Set<String> HOSTS = Set.of("docs.oracle.com", "openjdk.org", "docs.spring.io", "www.postgresql.org",
            "docs.docker.com", "kubernetes.io", "docs.aws.amazon.com", "developer.mozilla.org", "www.rfc-editor.org", "datatracker.ietf.org", "redis.io",
            "docs.kernel.org", "www.kernel.org", "man7.org", "pubs.opengroup.org", "pages.cs.wisc.edu");
    public static URI validate(String value) {
        try {
            URI uri = URI.create(value);
            if (value.length() > 2000 || !"https".equals(uri.getScheme()) || !HOSTS.contains(uri.getHost())
                    || uri.getRawUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)
                    || uri.getRawQuery() != null || uri.getRawFragment() != null || value.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException();
            return uri;
        } catch (Exception exception) { throw new GenerationFailure("UNTRUSTED_SOURCE_URL", false); }
    }
    public static boolean publicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] b = address.getAddress();
        int a = b[0] & 255, c = b[1] & 255;
        if (b.length == 16) return (a & 0xe0) == 0x20 && !(a == 0x20 && c == 0x01 && (b[2] & 255) == 0x0d && (b[3] & 255) == 0xb8)
                && !(a == 0x20 && c == 0x02) && !(a == 0x20 && c == 0x01 && b[2] == 0 && b[3] == 0);
        return a != 0 && a != 127 && a != 10 && a < 224 && !(a == 100 && c >= 64 && c <= 127)
                && !(a == 169 && c == 254) && !(a == 172 && c >= 16 && c <= 31) && !(a == 192 && (c == 168 || c == 0 || c == 2))
                && !(a == 198 && (c == 18 || c == 19 || c == 51)) && !(a == 203 && c == 0);
    }
    @Override public InetAddress[] resolve(String host) throws UnknownHostException {
        if (!HOSTS.contains(host)) throw new UnknownHostException("Source host denied");
        InetAddress[] addresses = InetAddress.getAllByName(host);
        for (var address : addresses) if (!publicAddress(address)) throw new UnknownHostException("Source address denied");
        return addresses;
    }
    @Override public String resolveCanonicalHostname(String host) throws UnknownHostException {
        if (!HOSTS.contains(host)) throw new UnknownHostException("Source host denied");
        return host;
    }
}
