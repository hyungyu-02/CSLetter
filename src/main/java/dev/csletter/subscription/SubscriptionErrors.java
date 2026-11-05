package dev.csletter.subscription;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice(assignableTypes = SubscriptionController.class)
public class SubscriptionErrors {
    public record ErrorResponse(String code) {}

    @ExceptionHandler(SubscriptionProblem.class)
    public ResponseEntity<ErrorResponse> problem(SubscriptionProblem problem) {
        return ResponseEntity.status(problem.status()).body(new ErrorResponse(problem.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> invalidJson() {
        return ResponseEntity.badRequest().body(new ErrorResponse("INVALID_SUBSCRIPTION_SCHEDULE"));
    }
}
