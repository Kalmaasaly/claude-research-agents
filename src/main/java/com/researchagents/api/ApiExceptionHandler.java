package com.researchagents.api;

import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.errors.UnauthorizedException;
import com.researchagents.access.UsageLimitExceededException;
import com.researchagents.agent.AgentException;
import com.researchagents.ops.CapacityExceededException;
import com.researchagents.ops.OpsAlerts;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Maps agent and Claude API failures to RFC 9457 problem responses. The response says only what the caller can
 * act on; the cause is logged with an {@code errorId} that the response also carries, so a support request can
 * be matched to the log.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    static final String RESEARCH_FAILED = "The research could not be completed. Try rephrasing the question, "
            + "or try again later.";
    static final String UNAVAILABLE = "The research service is temporarily unavailable. Try again later.";
    static final String BUSY = "The research service is busy. Try again shortly.";
    static final long BUSY_RETRY_SECONDS = 30;

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private final OpsAlerts alerts;

    public ApiExceptionHandler(OpsAlerts alerts) {
        this.alerts = alerts;
    }

    @ExceptionHandler(AgentException.class)
    public ProblemDetail agentFailed(AgentException e) {
        String errorId = errorId();
        log.warn("[{}] Agent did not produce a result: {}", errorId, e.getMessage());
        return problem(HttpStatus.BAD_GATEWAY, RESEARCH_FAILED, errorId);
    }

    @ExceptionHandler(UsageLimitExceededException.class)
    public ResponseEntity<ProblemDetail> limitReached(UsageLimitExceededException e) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS);
        if (e.retryAfterSeconds() > 0) {
            response.header(HttpHeaders.RETRY_AFTER, Long.toString(e.retryAfterSeconds()));
        }
        return response.body(ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, e.getMessage()));
    }

    @ExceptionHandler(CapacityExceededException.class)
    public ResponseEntity<ProblemDetail> capacityReached(CapacityExceededException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(e.retryAfterSeconds()))
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage()));
    }

    @ExceptionHandler(JobQueueFullException.class)
    public ResponseEntity<ProblemDetail> queueFull(JobQueueFullException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(JobQueueFullException.RETRY_AFTER_SECONDS))
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage()));
    }

    @ExceptionHandler(UnauthorizedException.class)
    public ResponseEntity<ProblemDetail> unauthorized(UnauthorizedException e) {
        String errorId = errorId();
        log.error("[{}] The Claude API rejected the credentials: check ANTHROPIC_API_KEY", errorId, e);
        alerts.alert("claude-credentials", "The Claude API rejected the Anthropic API key (HTTP 401). "
                + "Every research request fails until ANTHROPIC_API_KEY is fixed. Error id " + errorId + ".");
        return unavailable(errorId);
    }

    @ExceptionHandler(RateLimitException.class)
    public ResponseEntity<ProblemDetail> rateLimited(RateLimitException e) {
        String errorId = errorId();
        log.warn("[{}] Claude API rate limit reached", errorId);
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(BUSY_RETRY_SECONDS))
                .body(problem(HttpStatus.TOO_MANY_REQUESTS, BUSY, errorId));
    }

    @ExceptionHandler(AnthropicServiceException.class)
    public ResponseEntity<ProblemDetail> apiError(AnthropicServiceException e) {
        String errorId = errorId();
        log.error("[{}] Claude API error {}: {}", errorId, e.statusCode(), e.getMessage(), e);
        if (e.statusCode() < 500) {
            // 4xx other than 401 and 429: usually the account (credit balance, permissions) or the request setup
            alerts.alert("claude-" + e.statusCode(), "The Claude API refused a request with HTTP " + e.statusCode()
                    + " (for example a low credit balance). Error id " + errorId + ".");
        }
        return unavailable(errorId);
    }

    @ExceptionHandler(AnthropicIoException.class)
    public ResponseEntity<ProblemDetail> network(AnthropicIoException e) {
        String errorId = errorId();
        log.error("[{}] Could not reach the Claude API", errorId, e);
        return unavailable(errorId);
    }

    /** The problem a failed job reports: the same status and detail the synchronous endpoint would return. */
    public ProblemDetail describe(Exception e) {
        if (e instanceof AgentException agent) {
            return agentFailed(agent);
        }
        if (e instanceof UnauthorizedException unauthorized) {
            return unauthorized(unauthorized).getBody();
        }
        if (e instanceof RateLimitException rateLimit) {
            return rateLimited(rateLimit).getBody();
        }
        if (e instanceof AnthropicServiceException service) {
            return apiError(service).getBody();
        }
        if (e instanceof AnthropicIoException io) {
            return network(io).getBody();
        }
        String errorId = errorId();
        log.error("[{}] Job failed unexpectedly", errorId, e);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "The job failed unexpectedly.", errorId);
    }

    private static ResponseEntity<ProblemDetail> unavailable(String errorId) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(problem(HttpStatus.SERVICE_UNAVAILABLE, UNAVAILABLE, errorId));
    }

    private static ProblemDetail problem(HttpStatus status, String detail, String errorId) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("errorId", errorId);
        return problem;
    }

    private static String errorId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
