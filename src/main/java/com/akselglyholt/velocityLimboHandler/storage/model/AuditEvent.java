package com.akselglyholt.velocityLimboHandler.storage.model;

public enum AuditEvent {
    REGISTER,
    LOGIN_OK,
    LOGIN_FAIL,
    LOGOUT,
    PASSWORD_CHANGE,
    EMAIL_CHANGE,
    TOTP_ENABLE,
    TOTP_DISABLE,
    TOTP_OK,
    TOTP_FAIL,
    SESSION_TRUST,
    PROFILE_CONFLICT,
    PREMIUM_LINK,
    PREMIUM_TAKEOVER;

    public String storageKey() {
        return name().toLowerCase();
    }
}
