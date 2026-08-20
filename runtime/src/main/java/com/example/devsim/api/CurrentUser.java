package com.example.devsim.api;

import com.example.devsim.shared.error.ApiException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** M2: identity comes from the authenticated SecurityContext (populated by TokenAuthFilter). */
@Component
public class CurrentUser {

    /** Username of the authenticated caller; throws 401 when absent. */
    public String require() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getPrincipal())) {
            throw ApiException.unauthorized("AUTH_REQUIRED", "Authentication required");
        }
        return auth.getName();
    }

    /** Role of the authenticated caller (without the ROLE_ prefix), or null when absent. */
    public String role() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getAuthorities().isEmpty()) {
            return null;
        }
        String authority = auth.getAuthorities().iterator().next().getAuthority();
        return authority != null && authority.startsWith("ROLE_") ? authority.substring(5) : authority;
    }
}
