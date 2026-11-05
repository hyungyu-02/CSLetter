package dev.csletter.auth;

/** 외부 Provider로 교체할 때도 인증·토큰 정책은 이 경계 밖에 유지합니다. */
public interface AuthMailSender {
    void send(String email, String magicLink);
}
