package com.researchagents.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.validation.ValidationBindHandler;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

class ApiKeysTest {

    private static final String KEY = "test-key";
    private static final String KEY_SHA256 = "62af8704764faf8ea82fc61ce9c4c3908b6cb97d463a634e9e587d7c885db0ef";

    private static AccessProperties.Client client(String id, String hash) {
        return new AccessProperties.Client(id, hash, 10, 2, 5.00);
    }

    @Test
    void findsTheClientOfAKeyByItsHash() {
        ApiKeys keys = new ApiKeys(new AccessProperties(true, List.of(client("acme", KEY_SHA256.toUpperCase()))));

        assertThat(keys.find(KEY)).map(AccessProperties.Client::id).contains("acme");
        assertThat(keys.find("  " + KEY + " ")).isPresent();
        assertThat(keys.find("wrong-key")).isEmpty();
        assertThat(keys.find(KEY_SHA256)).isEmpty(); // the hash itself is not a key
        assertThat(keys.find(null)).isEmpty();
        assertThat(keys.find(" ")).isEmpty();
    }

    @Test
    void refusesToStartWithAccessEnabledAndNoClient() {
        assertThatThrownBy(() -> new ApiKeys(new AccessProperties(true, List.of())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no API client is configured");
    }

    @Test
    void startsWithoutClientsWhenAccessIsDisabled() {
        new ApiKeys(new AccessProperties(false, List.of()));
    }

    @Test
    void refusesDuplicateIdsAndKeys() {
        assertThatThrownBy(() -> new ApiKeys(new AccessProperties(true,
                List.of(client("acme", KEY_SHA256), client("acme", "b".repeat(64))))))
                .hasMessageContaining("Two API clients have the id \"acme\"");
        assertThatThrownBy(() -> new ApiKeys(new AccessProperties(true,
                List.of(client("acme", KEY_SHA256), client("other", KEY_SHA256)))))
                .hasMessageContaining("same key as another client");
    }

    private static AccessProperties bind(Map<String, String> settings) {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        Binder binder = new Binder(new MapConfigurationPropertySource(settings));
        return binder.bindOrCreate("access", org.springframework.boot.context.properties.bind.Bindable.of(
                AccessProperties.class), new ValidationBindHandler(validator));
    }

    @Test
    void bindsAClientWithDefaultLimits() {
        AccessProperties properties = bind(Map.of(
                "access.clients[0].id", "acme",
                "access.clients[0].key-sha256", KEY_SHA256));

        assertThat(properties.enabled()).isTrue();
        assertThat(properties.clients()).containsExactly(new AccessProperties.Client("acme", KEY_SHA256, 10, 2, 5.00));
    }

    @Test
    void rejectsAKeyHashThatIsNotSha256() {
        assertThatThrownBy(() -> bind(Map.of(
                "access.clients[0].id", "acme",
                "access.clients[0].key-sha256", "plain-text-key")))
                .isInstanceOf(BindException.class)
                .hasStackTraceContaining("must be a SHA-256 hash");
    }
}
