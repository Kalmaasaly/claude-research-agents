package com.researchagents.access;

import com.researchagents.store.ClientStore;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rejects every {@code /api/} request without the key of an active caller, sent as
 * {@code Authorization: Bearer <key>} or {@code X-API-Key: <key>}. The caller is stored in the request attribute
 * {@link #CLIENT}.
 */
@Component
public class ApiKeyFilter extends OncePerRequestFilter {

    public static final String CLIENT = "com.researchagents.access.ApiKeyFilter.client";
    public static final String API_KEY_HEADER = "X-API-Key";

    private static final Logger log = LoggerFactory.getLogger(ApiKeyFilter.class);

    private final AccessProperties properties;
    private final ClientStore clients;

    public ApiKeyFilter(AccessProperties properties, ClientStore clients) {
        if (properties.enabled() && !properties.adminEnabled()) {
            throw new IllegalStateException("access.enabled is true but access.admin-key-sha256 is not set, so no "
                    + "caller could ever be created. Set ACCESS_ADMIN_KEY_SHA256 (see README, \"API keys and "
                    + "limits\"), or set ACCESS_ENABLED=false for local development only.");
        }
        this.properties = properties;
        this.clients = clients;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !properties.enabled() || !request.getRequestURI().startsWith(request.getContextPath() + "/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String key = Credentials.from(request, API_KEY_HEADER);
        Optional<ApiClient> client = key == null ? Optional.empty()
                : clients.findActiveByKeySha256(ApiKeys.sha256(key));
        if (client.isEmpty()) {
            log.info("Rejected {} {}: {} API key", request.getMethod(), request.getRequestURI(),
                    key == null ? "no" : "unknown");
            Credentials.unauthorized(response, key == null
                    ? "An API key is required. Send it as \"Authorization: Bearer <key>\" or \"X-API-Key: <key>\"."
                    : "The API key is not valid.");
            return;
        }
        request.setAttribute(CLIENT, client.get());
        chain.doFilter(request, response);
    }

    /** Reading a key from a request and refusing one. */
    static final class Credentials {

        private Credentials() {
        }

        /** The key from {@code header} or from {@code Authorization: Bearer}; {@code null} if neither is sent. */
        static String from(HttpServletRequest request, String header) {
            String value = request.getHeader(header);
            if (value != null && !value.isBlank()) {
                return value.strip();
            }
            String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
                String token = authorization.substring(7).strip();
                return token.isEmpty() ? null : token;
            }
            return null;
        }

        static void unauthorized(HttpServletResponse response, String detail) throws IOException {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            problem(response, HttpServletResponse.SC_UNAUTHORIZED, "Unauthorized", detail);
        }

        static void problem(HttpServletResponse response, int status, String title, String detail)
                throws IOException {
            response.setStatus(status);
            response.setContentType("application/problem+json");
            response.setCharacterEncoding("UTF-8");
            response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"" + title + "\",\"status\":" + status
                    + ",\"detail\":\"" + detail.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}");
        }
    }
}
