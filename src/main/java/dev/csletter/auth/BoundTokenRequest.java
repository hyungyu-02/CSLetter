package dev.csletter.auth;

import org.springframework.security.authentication.ott.GenerateOneTimeTokenRequest;

/** 링크를 요청한 브라우저 세션에 토큰을 묶습니다. */
final class BoundTokenRequest extends GenerateOneTimeTokenRequest {
    private final String bindingHash;

    BoundTokenRequest(String email, String bindingHash) {
        super(email);
        this.bindingHash = bindingHash;
    }

    String bindingHash() { return bindingHash; }
}
