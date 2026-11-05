package dev.csletter.email;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("csletter.email")
public record EmailProperties(@DefaultValue("disabled") String provider,
                              @DefaultValue("") String apiKey,
                              @DefaultValue("CSLetter <letters@csletter.local>") String from,
                              @DefaultValue("") String linkSecret,
                              @DefaultValue("") String webhookSecret,
                              @DefaultValue("600") long minIntervalMillis) {
    @Override public String toString() { return "EmailProperties[redacted]"; }
}
