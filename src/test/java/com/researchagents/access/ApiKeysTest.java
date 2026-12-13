package com.researchagents.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.researchagents.store.MemoryClientStore;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ApiKeysTest {

    private static final String KEY = "test-key";
    private static final String KEY_SHA256 = "62af8704764faf8ea82fc61ce9c4c3908b6cb97d463a634e9e587d7c885db0ef";

    @Test
    void hashesAKeyWithSha256() {
        assertThat(ApiKeys.sha256(KEY)).isEqualTo(KEY_SHA256);
        assertThat(ApiKeys.sha256("  " + KEY + " ")).isEqualTo(KEY_SHA256);
    }

    @Test
    void matchesAKeyAgainstItsHashOnly() {
        assertThat(ApiKeys.matches(KEY, KEY_SHA256)).isTrue();
        assertThat(ApiKeys.matches(KEY, KEY_SHA256.toUpperCase())).isTrue();
        assertThat(ApiKeys.matches("wrong-key", KEY_SHA256)).isFalse();
        assertThat(ApiKeys.matches(KEY_SHA256, KEY_SHA256)).isFalse(); // the hash itself is not a key
        assertThat(ApiKeys.matches(null, KEY_SHA256)).isFalse();
        assertThat(ApiKeys.matches(" ", KEY_SHA256)).isFalse();
        assertThat(ApiKeys.matches(KEY, "")).isFalse();
    }

    @Test
    void newKeysAreRandomAndRecognizable() {
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            String key = ApiKeys.newKey();
            assertThat(key).matches("rd_[0-9a-f]{48}");
            keys.add(key);
        }
        assertThat(keys).hasSize(100);
    }

    @Test
    void refusesToStartWithAccessEnabledAndNoAdminKey() {
        assertThatThrownBy(() -> new ApiKeyFilter(new AccessProperties(true, "", 10, 2, 5.00),
                new MemoryClientStore()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("access.admin-key-sha256 is not set");
    }

    @Test
    void startsWithoutAnAdminKeyWhenAccessIsDisabled() {
        new ApiKeyFilter(new AccessProperties(false, "", 10, 2, 5.00), new MemoryClientStore());
    }
}
