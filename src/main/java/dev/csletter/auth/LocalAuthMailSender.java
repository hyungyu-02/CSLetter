package dev.csletter.auth;

import org.springframework.context.annotation.Profile;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

@Component
@Profile("local & !prod")
public class LocalAuthMailSender implements AuthMailSender {
    private final JavaMailSender mail;
    private final AuthEmailRenderer renderer;

    public LocalAuthMailSender(JavaMailSender mail, AuthEmailRenderer renderer) {
        this.mail = mail;
        this.renderer = renderer;
    }

    @Override
    public void send(String email, String magicLink) {
        try {
            var message = mail.createMimeMessage();
            var helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom("no-reply@csletter.local");
            helper.setTo(email);
            helper.setSubject("CSLetter 가입 및 로그인 링크");
            helper.setText(renderer.text(magicLink), renderer.html(magicLink));
            mail.send(message);
        } catch (Exception failure) {
            throw new IllegalStateException("Authentication email cannot be sent");
        }
    }
}
