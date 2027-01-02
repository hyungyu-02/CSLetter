package dev.csletter.subscription;

public final class SubscriptionProblem extends RuntimeException {
    private final int status;

    SubscriptionProblem(int status, String code) {
        super(code);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
