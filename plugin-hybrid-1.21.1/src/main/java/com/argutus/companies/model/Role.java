package com.argutus.companies.model;

/** Company roles (SPEC section 1). CEO > BOARD > EMPLOYEE. */
public enum Role {
    CEO("CEO", 3),
    BOARD("Board", 2),
    EMPLOYEE("Employee", 1);

    private final String display;
    private final int level;

    Role(String display, int level) {
        this.display = display;
        this.level = level;
    }

    public String display() {
        return display;
    }

    public int level() {
        return level;
    }

    public boolean atLeast(Role other) {
        return this.level >= other.level;
    }
}
