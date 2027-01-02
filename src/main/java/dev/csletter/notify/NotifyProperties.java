package dev.csletter.notify;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 비어 있으면 레터 생성 알림을 보내지 않습니다. 웹훅 URL은 비밀값이라 toString과 로그에 남기지 않습니다. */
@ConfigurationProperties("csletter.notify")
public record NotifyProperties(String discordLetterWebhookUrl) {
    public NotifyProperties {
        discordLetterWebhookUrl = discordLetterWebhookUrl == null ? "" : discordLetterWebhookUrl.strip();
        if (!discordLetterWebhookUrl.isEmpty()) {
            URI uri;
            try {
                uri = URI.create(discordLetterWebhookUrl);
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("Invalid Discord letter webhook URL");
            }
            boolean discordHost = "discord.com".equals(uri.getHost()) || "discordapp.com".equals(uri.getHost());
            if (!"https".equals(uri.getScheme())
                    || !discordHost
                    || uri.getPath() == null
                    || !uri.getPath().startsWith("/api/webhooks/"))
                throw new IllegalArgumentException("Invalid Discord letter webhook URL");
        }
    }

    public boolean discordEnabled() {
        return !discordLetterWebhookUrl.isEmpty();
    }

    @Override
    public String toString() {
        return "NotifyProperties[discord=" + (discordEnabled() ? "configured" : "disabled") + "]";
    }
}
