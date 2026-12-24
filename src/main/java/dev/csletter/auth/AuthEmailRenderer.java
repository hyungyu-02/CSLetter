package dev.csletter.auth;

import dev.csletter.email.EmailLayout;
import org.jsoup.nodes.Entities;
import org.springframework.stereotype.Component;

@Component
public class AuthEmailRenderer {
    private final EmailLayout layout = new EmailLayout();
    private final String template = EmailLayout.read("email/login.html");

    public String html(String magicLink) {
        String link = Entities.escape(magicLink);
        return layout.wrap("이메일로 안전하게 시작하세요. 10분 안에 로그인 링크를 열어 주세요.",
                template.formatted(link, link, link));
    }

    public String text(String magicLink) {
        return "CSLetter 로그인\n\n10분 안에 링크를 열고 확인 버튼을 눌러 주세요. 링크를 연 기기에서 로그인됩니다.\n"
                + magicLink + "\n\n링크는 한 번만 사용할 수 있습니다. 요청하지 않았다면 무시하세요.";
    }
}
