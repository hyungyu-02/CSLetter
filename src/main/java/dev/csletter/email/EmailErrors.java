package dev.csletter.email;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice(
        assignableTypes = {
            ResendWebhookController.class,
            UnsubscribeController.class,
            DevelopmentEmailController.class,
            dev.csletter.user.AccountController.class
        })
public class EmailErrors {
    public record ErrorResponse(String code) {}

    @ExceptionHandler(EmailProblem.class)
    public ResponseEntity<ErrorResponse> problem(EmailProblem problem) {
        return ResponseEntity.status(problem.status()).body(new ErrorResponse(problem.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> invalidJson() {
        return ResponseEntity.badRequest().body(new ErrorResponse("INVALID_EMAIL_REQUEST"));
    }
}
