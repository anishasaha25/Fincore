package com.fincore.common;

/** The authenticated principal performing an action. */
public record Actor(long id, String role) {
    public boolean isAdmin() { return "ADMIN".equals(role); }
}
