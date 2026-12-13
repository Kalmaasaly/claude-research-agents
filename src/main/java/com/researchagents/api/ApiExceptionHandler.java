package com.researchagents.api;

import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.errors.UnauthorizedException;
import com.researchagents.access.UsageLimitExceededException;
import com.researchagents.agent.AgentException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps agent and Claude API failures to RFC 9457 problem responses. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(AgentException.class)
    public ProblemDetail agentFailed(AgentException e) {
        log.warn("Agent did not produce a result: {}", e.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
    }

    @ExceptionHandler(UsageLimitExceededException.class)
    public ResponseEntity<ProblemDetail> limitReached(UsageLimitExceededException e) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS);
        if (e.retryAfterSeconds() > 0) {
            response.header(HttpHeaders.RETRY_AFTER, Long.toString(e.retryAfterSeconds()));
        }
        return response.body(ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, e.getMessage()));
    }

    @ExceptionHandler(UnauthorizedException.class)
    public ProblemDetail unauthorized(UnauthorizedException e) {
        log.error("Claude API authentication failed", e);
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY,
                "The Claude API rejected the credentials. Check the ANTHROPIC_API_KEY environment variable.");
    }

    @ExceptionHandler(RateLimitException.class)
    public ProblemDetail rateLimited(RateLimitException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS,
                "Claude API rate limit reached. Try again shortly.");
    }

    @ExceptionHandler(AnthropicServiceException.class)
    public ProblemDetail apiError(AnthropicServiceException e) {
        log.error("Claude API error {}", e.statusCode(), e);
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY,
                "Claude API error " + e.statusCode() + ": " + e.getMessage());
    }

    @ExceptionHandler(AnthropicIoException.class)
    public ProblemDetail network(AnthropicIoException e) {
        log.error("Could not reach the Claude API", e);
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "Could not reach the Claude API.");
    }

    @ExceptionHandler(JobQueueFullException.class)
    public ResponseEntity<ProblemDetail> queueFull(JobQueueFullException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(JobQueueFullException.RETRY_AFTER_SECONDS))
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage()));
    }

    /** The problem a failed job reports: the same status and detail the synchronous endpoint would return. */
    public ProblemDetail describe(Exception e) {
        if (e instanceof AgentException agent) {
            return agentFailed(agent);
        }
        if (e instanceof UnauthorizedException unauthorized) {
            return unauthorized(unauthorized);
        }
        if (e instanceof RateLimitException rateLimit) {
            return rateLimited(rateLimit);
        }
        if (e instanceof AnthropicServiceException service) {
            return apiError(service);
        }
        if (e instanceof AnthropicIoException io) {
            return network(io);
        }
        log.error("Job failed unexpectedly", e);
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "The job failed unexpectedly.");
    }
}
