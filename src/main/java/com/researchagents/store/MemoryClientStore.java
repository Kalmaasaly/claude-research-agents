package com.researchagents.store;

import com.researchagents.access.ApiClient;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Callers in memory, for local development: lost when the service stops. */
@Component
@Profile("!postgres")
public class MemoryClientStore implements ClientStore {

    private final Map<String, ApiClient> clients = new ConcurrentHashMap<>();

    @Override
    public Optional<ApiClient> findActiveByKeySha256(String keySha256) {
        return clients.values().stream()
                .filter(client -> client.active() && client.keySha256().equals(keySha256))
                .findFirst();
    }

    @Override
    public Optional<ApiClient> find(String id) {
        return Optional.ofNullable(clients.get(id));
    }

    @Override
    public List<ApiClient> findAll() {
        return clients.values().stream().sorted(Comparator.comparing(ApiClient::id)).toList();
    }

    @Override
    public synchronized void insert(ApiClient client) {
        if (clients.containsKey(client.id())) {
            throw new DuplicateException("A client with the id \"" + client.id() + "\" already exists.");
        }
        if (clients.values().stream().anyMatch(other -> other.keySha256().equals(client.keySha256()))) {
            throw new DuplicateException("Another client has the same key.");
        }
        clients.put(client.id(), client);
    }

    @Override
    public synchronized void update(ApiClient client) {
        clients.computeIfPresent(client.id(), (id, old) -> client);
    }
}
