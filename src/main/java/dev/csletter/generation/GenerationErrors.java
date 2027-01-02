package dev.csletter.generation;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = DevelopmentGenerationController.class)
public class GenerationErrors {
    @ExceptionHandler(GenerationFailure.class)
    public ResponseEntity<Map<String, String>> failure(GenerationFailure failure) {
        String code = failure.getMessage();
        int status = code.startsWith("DEVELOPMENT")
                ? 403
                : code.equals("TOPIC_NOT_FOUND") || code.equals("REVISION_NOT_AVAILABLE")
                        ? 404
                        : code.equals("GENERATION_DISABLED") ? 503 : 409;
        return ResponseEntity.status(status).body(Map.of("code", code));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, String>> badId() {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_TOPIC_ID"));
    }
}
