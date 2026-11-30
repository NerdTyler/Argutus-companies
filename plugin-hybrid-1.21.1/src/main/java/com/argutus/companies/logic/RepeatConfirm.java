package com.argutus.companies.logic;

/**
 * Pure repeat-to-confirm arming (audit-fix SMALL-1, 1.3.14): an
 * irreversible text command is first ARMED with a quote, and only
 * a repeat of the same command — same key — inside a short window
 * executes. The armed state is keyed by the exact target (for the
 * bank forgive leg, the loan's full id), so arming one loan never
 * confirms a different one, and an armed confirm dies with its
 * window whether or not it is ever repeated. No Bukkit, no state
 * of its own — the command layer holds one {@link Armed} per
 * player in a map and this class decides match/expiry.
 */
public final class RepeatConfirm {

    /** How long an armed confirm stays live, in milliseconds. */
    public static final long WINDOW_MILLIS = 30_000L;

    /** One armed confirm: the target key and the instant it expires. */
    public record Armed(String key, long expiresAtMillis) {
    }

    private RepeatConfirm() {
    }

    /** Arm a confirm for {@code key} starting at {@code nowMillis}. */
    public static Armed arm(String key, long nowMillis) {
        return new Armed(key, nowMillis + WINDOW_MILLIS);
    }

    /**
     * True only when {@code armed} exists, was armed for exactly
     * {@code key}, and {@code nowMillis} is still inside its window.
     * A different key, a null arm, or an expired arm never matches.
     */
    public static boolean matches(Armed armed, String key, long nowMillis) {
        return armed != null && key != null && key.equals(armed.key())
                && nowMillis < armed.expiresAtMillis();
    }
}
