package dev.csletter.common;

public final class Checks {
    private Checks() {}

    public static String text(String value, String field, int maxLength) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new IllegalArgumentException(field + " must be nonblank and at most " + maxLength + " characters");
        }
        return value;
    }

    public static long order(long value) {
        if (value <= 0) throw new IllegalArgumentException("sortOrder must be positive");
        return value;
    }
}
