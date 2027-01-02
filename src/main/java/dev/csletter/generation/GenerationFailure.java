package dev.csletter.generation;

import java.time.Duration;

/** 원문 Provider 오류/비밀값을 예외에 넣지 않습니다. */
public class GenerationFailure extends RuntimeException {
    private final boolean retryable;
    private final Duration retryAfter;

    public GenerationFailure(String code, boolean retryable) {
        this(code, retryable, Duration.ZERO);
    }

    public GenerationFailure(String code, boolean retryable, Duration retryAfter) {
        super(code);
        this.retryable = retryable;
        this.retryAfter = retryAfter;
    }

    public boolean retryable() {
        return retryable;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
