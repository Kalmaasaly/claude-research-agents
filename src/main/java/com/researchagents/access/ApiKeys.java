package com.researchagents.access;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Looks up the client an API key belongs to. Keys are compared by their SHA-256 hash only. */
@Component
public class ApiKeys {

    private final Map<String, AccessProperties.Client> clientsByHash = new HashMap<>();

    public ApiKeys(AccessProperties properties) {
        if (properties.enabled() && properties.clients().isEmpty()) {
            throw new IllegalStateException("access.enabled is true but no API client is configured. Add at least "
                    + "one entry under access.clients (see README, \"API keys and limits\"), or set "
                    + "access.enabled=false for local development only.");
        }
        Set<String> ids = new HashSet<>();
        for (AccessProperties.Client client : properties.clients()) {
            if (!ids.add(client.id())) {
                throw new IllegalStateException("Two API clients have the id \"" + client.id() + "\".");
            }
            if (clientsByHash.put(client.keySha256().toLowerCase(Locale.ROOT), client) != null) {
                throw new IllegalStateException("API client \"" + client.id() + "\" has the same key as another client.");
            }
        }
    }

    public Optional<AccessProperties.Client> find(String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(clientsByHash.get(sha256(apiKey.strip())));
    }

    static String sha256(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
