package com.researchagents.admin;

import com.researchagents.access.AccessProperties;
import com.researchagents.access.ApiClient;
import com.researchagents.access.ApiKeys;
import com.researchagents.store.ClientStore;
import com.researchagents.store.UsageLedger;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Managing callers without a restart, and the usage records to bill them. Protected by the admin key
 * ({@link com.researchagents.access.AdminKeyFilter}).
 */
@RestController
@RequestMapping("/admin/v1")
public class AdminController {

    private static final Logger log = LoggerFactory.getLogger(AdminController.class);
    private static final int MAX_USAGE_DAYS = 366;

    private final ClientStore clients;
    private final UsageLedger ledger;
    private final AccessProperties access;
    private final Clock clock;

    @Autowired
    public AdminController(ClientStore clients, UsageLedger ledger, AccessProperties access) {
        this(clients, ledger, access, Clock.systemUTC());
    }

    AdminController(ClientStore clients, UsageLedger ledger, AccessProperties access, Clock clock) {
        this.clients = clients;
        this.ledger = ledger;
        this.access = access;
        this.clock = clock;
    }

    /**
     * @param id                lowercase letters, digits and dashes, 2-40 characters
     * @param requestsPerMinute {@code null} for {@code access.default-requests-per-minute}
     * @param maxConcurrent     {@code null} for {@code access.default-max-concurrent}
     * @param dailyBudgetUsd    {@code null} for {@code access.default-daily-budget-usd}
     */
    public record CreateClient(
            @NotBlank @Pattern(regexp = "[a-z0-9][a-z0-9-]{1,39}",
                    message = "must be 2-40 lowercase letters, digits or dashes") String id,
            @Positive Integer requestsPerMinute,
            @Positive Integer maxConcurrent,
            @Positive Double dailyBudgetUsd) {
    }

    /** Only the given limits change. */
    public record UpdateClient(@Positive Integer requestsPerMinute, @Positive Integer maxConcurrent,
            @Positive Double dailyBudgetUsd) {
    }

    /** A caller as the admin API shows it: never its key or key hash. */
    public record ClientView(String id, int requestsPerMinute, int maxConcurrent, double dailyBudgetUsd,
            boolean active, Instant createdAt) {

        static ClientView of(ApiClient client) {
            return new ClientView(client.id(), client.requestsPerMinute(), client.maxConcurrent(),
                    client.dailyBudgetUsd(), client.active(), client.createdAt());
        }
    }

    /** A caller and its new key. The key is shown only in this response: give it to the caller. */
    public record ClientWithKey(ClientView client, String apiKey) {
    }

    @PostMapping("/clients")
    public ResponseEntity<ClientWithKey> create(@Valid @RequestBody CreateClient request) {
        String key = ApiKeys.newKey();
        ApiClient client = new ApiClient(request.id(), ApiKeys.sha256(key),
                request.requestsPerMinute() == null ? access.defaultRequestsPerMinute() : request.requestsPerMinute(),
                request.maxConcurrent() == null ? access.defaultMaxConcurrent() : request.maxConcurrent(),
                request.dailyBudgetUsd() == null ? access.defaultDailyBudgetUsd() : request.dailyBudgetUsd(),
                true, clock.instant());
        try {
            clients.insert(client);
        } catch (ClientStore.DuplicateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A client with the id \"" + request.id()
                    + "\" already exists.");
        }
        log.info("Admin created client {}", client.id());
        return ResponseEntity.created(URI.create("/admin/v1/clients/" + client.id()))
                .body(new ClientWithKey(ClientView.of(client), key));
    }

    @GetMapping("/clients")
    public List<ClientView> list() {
        return clients.findAll().stream().map(ClientView::of).toList();
    }

    @GetMapping("/clients/{id}")
    public ClientView get(@PathVariable String id) {
        return ClientView.of(existing(id));
    }

    @PatchMapping("/clients/{id}")
    public ClientView update(@PathVariable String id, @Valid @RequestBody UpdateClient request) {
        ApiClient client = existing(id);
        ApiClient updated = client.withLimits(
                request.requestsPerMinute() == null ? client.requestsPerMinute() : request.requestsPerMinute(),
                request.maxConcurrent() == null ? client.maxConcurrent() : request.maxConcurrent(),
                request.dailyBudgetUsd() == null ? client.dailyBudgetUsd() : request.dailyBudgetUsd());
        clients.update(updated);
        log.info("Admin changed the limits of client {}", id);
        return ClientView.of(updated);
    }

    /** Replaces the caller's key: the old key stops working at once. Also reactivates a revoked caller. */
    @PostMapping("/clients/{id}/key")
    public ClientWithKey rotateKey(@PathVariable String id) {
        String key = ApiKeys.newKey();
        ApiClient updated = existing(id).withKeySha256(ApiKeys.sha256(key)).withActive(true);
        clients.update(updated);
        log.info("Admin replaced the key of client {}", id);
        return new ClientWithKey(ClientView.of(updated), key);
    }

    /** Revokes the caller: its key stops working at once. Its jobs and usage records are kept. */
    @DeleteMapping("/clients/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable String id) {
        clients.update(existing(id).withActive(false));
        log.info("Admin revoked client {}", id);
    }

    /**
     * Requests and cost per caller per UTC day, to bill callers: by default the current month so far.
     * {@code format=csv} returns a CSV file.
     */
    @GetMapping("/usage")
    public ResponseEntity<?> usage(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "json") String format) {
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        LocalDate start = from == null ? today.withDayOfMonth(1) : from;
        LocalDate end = to == null ? today : to;
        if (end.isBefore(start) || start.plusDays(MAX_USAGE_DAYS).isBefore(end)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "\"to\" must be on or after \"from\", at most " + MAX_USAGE_DAYS + " days later.");
        }
        List<UsageLedger.DailyUsage> rows = ledger.daily(start, end);
        if (!"csv".equalsIgnoreCase(format)) {
            return ResponseEntity.ok(rows);
        }
        StringBuilder csv = new StringBuilder("day,client_id,requests,cost_usd\n");
        for (UsageLedger.DailyUsage row : rows) {
            csv.append(row.day()).append(',').append(row.clientId() == null ? "" : row.clientId()).append(',')
                    .append(row.requests()).append(',').append(String.format(Locale.ROOT, "%.4f", row.costUsd()))
                    .append('\n');
        }
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv"))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"usage-" + start + "-to-" + end + ".csv\"")
                .body(csv.toString());
    }

    private ApiClient existing(String id) {
        return clients.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                "No client \"" + id + "\"."));
    }
}
