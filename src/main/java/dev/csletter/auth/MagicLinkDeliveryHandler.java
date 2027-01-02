package dev.csletter.auth;

import jakarta.servlet.http.*;
import java.io.IOException;
import org.springframework.security.authentication.ott.OneTimeToken;
import org.springframework.security.web.authentication.ott.OneTimeTokenGenerationSuccessHandler;
import org.springframework.stereotype.Component;

@Component
public class MagicLinkDeliveryHandler implements OneTimeTokenGenerationSuccessHandler {
    private final AuthMailSender mail;
    private final AuthProperties properties;
    private final JdbcMagicLinkService tokens;

    public MagicLinkDeliveryHandler(AuthMailSender mail, AuthProperties properties, JdbcMagicLinkService tokens) {
        this.mail = mail;
        this.properties = properties;
        this.tokens = tokens;
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, OneTimeToken token)
            throws IOException {
        String base = properties.baseUrl().toString().replaceAll("/+$", "");
        try {
            mail.send(token.getUsername(), base + "/auth/confirm.html#token=" + token.getTokenValue());
        } catch (RuntimeException failure) {
            tokens.revoke(token.getTokenValue());
            AuthResponses.write(response, 503, "AUTH_MAIL_UNAVAILABLE");
            return;
        }
        AuthResponses.write(response, 202, "MAGIC_LINK_REQUEST_ACCEPTED");
    }
}
