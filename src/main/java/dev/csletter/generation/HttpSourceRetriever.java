package dev.csletter.generation;

import static dev.csletter.generation.GenerationData.*;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Locale;
import java.util.concurrent.*;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.*;
import org.apache.hc.client5.http.impl.classic.*;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.jsoup.Jsoup;

public class HttpSourceRetriever implements SourceRetriever, AutoCloseable {
    private final CloseableHttpClient client;
    private final Clock clock;
    private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "source-http-deadline");
        t.setDaemon(true);
        return t;
    });

    public HttpSourceRetriever(Clock clock) {
        this.clock = clock;
        var connections = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(new SourcePolicy())
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.ofSeconds(5))
                        .setSocketTimeout(Timeout.ofSeconds(8))
                        .build())
                .build();
        client = HttpClients.custom()
                .setConnectionManager(connections)
                .disableRedirectHandling()
                .disableContentCompression()
                .disableAutomaticRetries()
                .disableCookieManagement()
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setResponseTimeout(Timeout.ofSeconds(8))
                        .setConnectionRequestTimeout(Timeout.ofSeconds(5))
                        .build())
                .build();
    }

    HttpSourceRetriever(Clock clock, CloseableHttpClient client) {
        this.clock = clock;
        this.client = client;
    }

    @Override
    public Source retrieve(SourceRef ref) {
        var uri = SourcePolicy.validate(ref.url());
        try {
            var request = new HttpGet(uri);
            request.setHeader("User-Agent", "CSLetter-Source/1.0");
            request.setHeader("Accept-Encoding", "identity");
            var deadline = deadlines.schedule(request::cancel, 15, TimeUnit.SECONDS);
            try (var response = client.executeOpen(null, request, null)) {
                int status = response.getCode();
                if (status != 200)
                    throw new GenerationFailure("SOURCE_HTTP_ERROR", status == 408 || status == 429 || status >= 500);
                String type = response.getFirstHeader("Content-Type") == null
                        ? ""
                        : response.getFirstHeader("Content-Type")
                                .getValue()
                                .split(";", 2)[0]
                                .strip()
                                .toLowerCase(Locale.ROOT);
                if ((!type.equals("text/html") && !type.equals("text/plain"))
                        || response.getFirstHeader("Content-Encoding") != null)
                    throw new GenerationFailure("SOURCE_CONTENT_TYPE", false);
                try (var stream = response.getEntity().getContent()) {
                    byte[] bytes = stream.readNBytes(262145);
                    if (bytes.length > 262144) throw new GenerationFailure("SOURCE_TOO_LARGE", false);
                    var doc = Jsoup.parse(new String(bytes, StandardCharsets.UTF_8));
                    String title = type.startsWith("text/plain") ? uri.getPath() : doc.title();
                    doc.select("script,style,nav,header,footer,form,iframe,svg").remove();
                    var main = doc.selectFirst("main,article,[role=main]");
                    String content = type.startsWith("text/plain")
                            ? new String(bytes, StandardCharsets.UTF_8)
                            : (main == null ? doc.body() : main).text();
                    content = content.strip();
                    if (content.length() < 150) throw new GenerationFailure("SOURCE_INSUFFICIENT", false);
                    return new Source(
                            ref.id(),
                            ref.url(),
                            title.substring(0, Math.min(500, title.length())),
                            content.substring(0, Math.min(12000, content.length())),
                            clock.instant(),
                            "LIVE");
                }
            } finally {
                deadline.cancel(false);
            }
        } catch (GenerationFailure exception) {
            throw exception;
        } catch (Exception exception) {
            throw new GenerationFailure("SOURCE_NETWORK_ERROR", true);
        }
    }

    @Override
    public void close() throws Exception {
        deadlines.shutdownNow();
        client.close();
    }
}
