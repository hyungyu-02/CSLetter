package dev.csletter.subscription;

final class SubscriptionProblem extends RuntimeException {
    private final int status;
    SubscriptionProblem(int status, String code) { super(code); this.status = status; }
    int status() { return status; }
}
