package dev.tracemind.common;

/** Shared input constraints for product identifiers and order quantities. */
public final class Skus {

    public static final String PATTERN = "^[A-Z0-9-]{3,32}$";
    public static final int MAX_QUANTITY = 10;

    private Skus() {
    }
}
