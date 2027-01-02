package dev.csletter.email;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.mail.javamail.*;

public class MailpitLetterProvider implements LetterMailProvider {
    private final JavaMailSender mail;
    private final ObjectMapper json;

    public MailpitLetterProvider(JavaMailSender mail, ObjectMapper json) {
        this.mail = mail;
        this.json = json;
    }

    @Override
    public String name() {
        return "mailpit";
    }

    @Override
    public boolean supportsIdempotency() {
        return false;
    }

    @Override
    public ProviderResult send(String payload, String key) {
        try {
            var body = json.readTree(payload);
            var message = mail.createMimeMessage();
            var helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(body.path("from").asText());
            helper.setTo(body.path("to").get(0).asText());
            if (body.hasNonNull("reply_to"))
                helper.setReplyTo(body.path("reply_to").asText());
            helper.setSubject(body.path("subject").asText());
            helper.setText(body.path("text").asText(), body.path("html").asText());
            for (var field : body.path("headers").properties())
                message.setHeader(field.getKey(), field.getValue().asText());
            mail.send(message);
            return ProviderResult.accepted(message.getMessageID());
        } catch (Exception exception) {
            return ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "SMTP_RESULT_UNKNOWN");
        }
    }
}
