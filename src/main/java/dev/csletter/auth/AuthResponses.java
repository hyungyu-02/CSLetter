package dev.csletter.auth;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;

final class AuthResponses {
    private AuthResponses() {}

    static void write(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write("{\"code\":\"" + code + "\"}");
    }
}
