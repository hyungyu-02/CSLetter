package dev.csletter.admin;

final class AdminProblem extends RuntimeException {
    private final int status;

    AdminProblem(int status, String code) {
        super(code);
        this.status = status;
    }

    int status() {
        return status;
    }
}
