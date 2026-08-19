package com.example.devsim.api;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** M1 placeholder identity: X-User-Id header, defaulting to the single local user. */
@Component
public class CurrentUser {

    private final String defaultUser;

    public CurrentUser(@Value("${devsim.default-user}") String defaultUser) {
        this.defaultUser = defaultUser;
    }

    public String resolve(String headerValue) {
        return (headerValue == null || headerValue.isBlank()) ? defaultUser : headerValue.trim();
    }
}
