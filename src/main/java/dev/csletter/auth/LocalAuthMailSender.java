package dev.csletter.auth;

import org.springframework.context.annotation.Profile;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

@Component
@Profile("local & !prod")
public class LocalAuthMailSender implements AuthMailSender {
    private final JavaMailSender mail;
    public LocalAuthMailSender(JavaMailSender mail) { this.mail = mail; }

    @Override
    public void send(String email, String magicLink) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom("no-reply@csletter.local");
        message.setTo(email);
        message.setSubject("CSLetter 가입 및 로그인 링크");
        message.setText("요청한 브라우저에서 다음 링크를 열고 로그인 버튼을 누르세요. 링크는 만료 전 한 번만 사용할 수 있습니다.\n"
                + magicLink + "\n요청하지 않았다면 이 메일을 무시하세요.");
        mail.send(message);
    }
}
