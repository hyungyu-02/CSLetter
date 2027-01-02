package dev.csletter.common;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 주소창에 폴더까지만 입력해도 해당 화면을 엽니다. */
@RestController
public class PageRedirects {
    @GetMapping({"/admin", "/admin/", "/archive", "/archive/", "/auth", "/auth/", "/subscription", "/subscription/"})
    public ResponseEntity<Void> index(HttpServletRequest request) {
        return ResponseEntity.status(302)
                .location(URI.create("/" + request.getRequestURI().split("/")[1] + "/index.html"))
                .build();
    }
}
