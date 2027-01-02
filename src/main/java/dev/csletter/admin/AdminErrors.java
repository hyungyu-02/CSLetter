package dev.csletter.admin;

import dev.csletter.email.EmailProblem;
import dev.csletter.generation.GenerationFailure;
import dev.csletter.subscription.SubscriptionProblem;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = AdminController.class)
class AdminErrors {
    @ExceptionHandler
    ResponseEntity<Map<String, String>> admin(AdminProblem problem) {
        return code(problem.status(), problem.getMessage());
    }

    @ExceptionHandler
    ResponseEntity<Map<String, String>> email(EmailProblem problem) {
        return code(problem.status(), problem.getMessage());
    }

    @ExceptionHandler
    ResponseEntity<Map<String, String>> subscription(SubscriptionProblem problem) {
        return code(problem.status(), problem.getMessage());
    }

    @ExceptionHandler
    ResponseEntity<Map<String, String>> generation(GenerationFailure failure) {
        return code(
                switch (failure.getMessage()) {
                    case "TOPIC_NOT_FOUND" -> 404;
                    case "UNTRUSTED_SOURCE_URL" -> 400;
                    default -> 409;
                },
                failure.getMessage());
    }

    @ExceptionHandler
    ResponseEntity<Map<String, String>> conflict(DataIntegrityViolationException failure) {
        return code(409, "DATA_CONFLICT");
    }

    @ExceptionHandler({
        IllegalArgumentException.class,
        HttpMessageNotReadableException.class,
        MethodArgumentTypeMismatchException.class
    })
    ResponseEntity<Map<String, String>> invalid(Exception failure) {
        return code(400, "INVALID_ADMIN_REQUEST");
    }

    private static ResponseEntity<Map<String, String>> code(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("code", code));
    }
}
