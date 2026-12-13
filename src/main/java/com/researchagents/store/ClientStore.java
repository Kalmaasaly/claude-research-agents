package com.researchagents.store;

import com.researchagents.access.ApiClient;
import java.util.List;
import java.util.Optional;

/** The API callers. */
public interface ClientStore {

    /** The active caller whose key hashes to {@code keySha256}. */
    Optional<ApiClient> findActiveByKeySha256(String keySha256);

    Optional<ApiClient> find(String id);

    /** Every caller, revoked ones included, by id. */
    List<ApiClient> findAll();

    /** @throws DuplicateException if the id or the key is already used */
    void insert(ApiClient client);

    /** Saves the limits, key hash and active flag of an existing caller. */
    void update(ApiClient client);

    /** The id or key of a new caller is already used. */
    class DuplicateException extends RuntimeException {
        public DuplicateException(String message) {
            super(message);
        }
    }
}
