package com.researchagents.access;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Protects {@code /admin/} with the admin key ({@code access.admin-key-sha256}), sent as
 * {@code Authorization: Bearer <key>} or {@code X-Admin-Key: <key>}. Without an admin key configured, the admin
 * API does not exist ({@code 404}).
 */
@Component
public class AdminKeyFilter extends OncePerRequestFilter {

    public static final String ADMIN_KEY_HEADER = "X-Admin-Key";

    private static final Logger log = LoggerFactory.getLogger(AdminKeyFilter.class);

    private final AccessProperties properties;

    public AdminKeyFilter(AccessProperties properties) {
        this.properties = properties;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(request.getContextPath() + "/admin/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!properties.adminEnabled()) {
            ApiKeyFilter.Credentials.problem(response, HttpServletResponse.SC_NOT_FOUND, "Not Found",
                    "The admin API is turned off: set access.admin-key-sha256 to use it.");
            return;
        }
        String key = ApiKeyFilter.Credentials.from(request, ADMIN_KEY_HEADER);
        if (!ApiKeys.matches(key, properties.adminKeySha256())) {
            log.warn("Rejected admin request {} {}: {} admin key", request.getMethod(), request.getRequestURI(),
                    key == null ? "no" : "wrong");
            ApiKeyFilter.Credentials.unauthorized(response, "A valid admin key is required.");
            return;
        }
        chain.doFilter(request, response);
    }
}
