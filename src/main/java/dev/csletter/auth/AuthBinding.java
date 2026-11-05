package dev.csletter.auth;

import jakarta.servlet.http.HttpServletRequest;

final class AuthBinding {
    private static final String ATTRIBUTE = AuthBinding.class.getName();
    private AuthBinding() {}

    static String createHash(HttpServletRequest request) {
        var session = request.getSession();
        synchronized (session) {
            if (session.getAttribute(ATTRIBUTE) == null) session.setAttribute(ATTRIBUTE, TokenSecrets.random());
            return TokenSecrets.hash((String) session.getAttribute(ATTRIBUTE));
        }
    }

    static String existingHash(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute(ATTRIBUTE) instanceof String binding)) return null;
        return TokenSecrets.hash(binding);
    }
}
