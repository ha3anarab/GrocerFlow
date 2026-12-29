package com.hassan.GrocerFlow.identity.internal;

import com.hassan.GrocerFlow.shared.UnauthorizedException;

class InvalidRefreshTokenException extends UnauthorizedException {

    enum Reason {
        MISSING_OR_BLANK,
        NOT_FOUND,
        EXPIRED,
        REUSE_DETECTED,
        USER_NOT_FOUND
    }

    private final Reason reason;

    InvalidRefreshTokenException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    Reason getReason() {
        return reason;
    }
}
