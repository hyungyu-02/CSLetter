package dev.csletter.email;

public class EmailProblem extends RuntimeException {
    private final int status;

    public EmailProblem(int status, String code) {
        super(code);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
