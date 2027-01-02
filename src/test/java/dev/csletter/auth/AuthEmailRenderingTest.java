package dev.csletter.auth;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import jakarta.mail.*;
import jakarta.mail.internet.MimeMessage;
import java.util.*;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

class AuthEmailRenderingTest {
    private final AuthEmailRenderer renderer = new AuthEmailRenderer();
    private final String link = "https://csletter.example/auth/confirm.html#token=fixture&marker=preview";

    @Test
    void escapesLinkInBothButtonAndFallbackWithoutInjectingMarkup() {
        String hostile = link + "\"><img src=x onerror=alert(1)>";
        var html = Jsoup.parse(renderer.html(hostile));
        assertThat(html.select("script,form,[onerror],[onclick]")).isEmpty();
        assertThat(html.select("img").eachAttr("src"))
                .containsExactly("https://csletter.hyungyu.dev/brand/logo-lockup@2x.png");
        assertThat(html.select("a[href]").eachAttr("href")).containsExactly(hostile, hostile);
        assertThat(html.select("a").last().text()).isEqualTo(hostile);
        assertThat(html.selectFirst("h1").text()).contains("이메일로 시작해요");
    }

    @Test
    void localSenderIncludesUtf8HtmlAndPlainTextAlternativesWithSameFragmentLink() throws Exception {
        var mail = mock(JavaMailSender.class);
        when(mail.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        new LocalAuthMailSender(mail, renderer).send("preview@example.test", link);
        var captured = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mail).send(captured.capture());
        var message = captured.getValue();
        message.saveChanges();
        var parts = new HashMap<String, String>();
        collect(message, parts);
        assertThat(parts.get("text/plain")).isEqualTo(renderer.text(link));
        assertThat(Jsoup.parse(parts.get("text/html")).select("a[href]").eachAttr("href"))
                .containsOnly(link);
        assertThat(message.getSubject()).isEqualTo("CSLetter 가입 및 로그인 링크");
        assertThat(message.getAllRecipients()[0].toString()).isEqualTo("preview@example.test");
    }

    @Test
    void localTransportFailureDoesNotExposeProviderMessageOrLink() {
        var mail = mock(JavaMailSender.class);
        when(mail.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        doThrow(new MailSendException("private payload: " + link)).when(mail).send(any(MimeMessage.class));
        assertThatThrownBy(() -> new LocalAuthMailSender(mail, renderer).send("preview@example.test", link))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Authentication email cannot be sent")
                .hasNoCause();
    }

    private void collect(Part part, Map<String, String> output) throws Exception {
        if (part.isMimeType("multipart/*")) {
            var multipart = (Multipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) collect(multipart.getBodyPart(i), output);
        } else if (part.isMimeType("text/plain")) output.put("text/plain", (String) part.getContent());
        else if (part.isMimeType("text/html")) output.put("text/html", (String) part.getContent());
    }
}
