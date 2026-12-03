package io.github.vineetsaharan.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.io.IOException;

/**
 * Every failure the gateway produces becomes a short problem response. What went wrong stays in the log, tied to the
 * correlation id; the caller gets no stack trace, upstream address or exception text.
 */
@Component
@Order(-2) // ahead of Spring Boot's default handler (-1)
class GatewayErrorHandler implements ErrorWebExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(GatewayErrorHandler.class);

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable error) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(error);
        }
        HttpStatusCode status;
        if (error instanceof ResponseStatusException responseStatus) {
            status = responseStatus.getStatusCode();
        } else if (error instanceof IOException) {
            status = HttpStatus.BAD_GATEWAY; // the shortener could not be reached or hung up
        } else {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        if (status.is5xxServerError()) {
            // Typed first: getAttribute is generic, and passing it straight to String.valueOf picks the char[] overload.
            Object correlationId = exchange.getAttribute(CorrelationIdFilter.ATTRIBUTE);
            LOG.atWarn().addKeyValue("correlationId", String.valueOf(correlationId))
                    .addKeyValue("path", exchange.getRequest().getPath().value())
                    .setCause(error).log("request failed");
        }
        return Problems.write(exchange, status, title(status), detail(status));
    }

    private static String title(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> "Bad request";
            case 404 -> "Not found";
            case 405 -> "Method not allowed";
            case 502 -> "Bad gateway";
            case 503 -> "Service unavailable";
            case 504 -> "Gateway timeout";
            default -> status.is5xxServerError() ? "Server error" : "Request failed";
        };
    }

    private static String detail(HttpStatusCode status) {
        return switch (status.value()) {
            case 404 -> "There is nothing at this address.";
            case 405 -> "This method is not supported here.";
            case 502, 503 -> "The service behind this address could not be reached. Try again shortly.";
            case 504 -> "The service behind this address took too long to answer.";
            default -> status.is5xxServerError()
                    ? "The request could not be completed. Quote the correlation id when reporting this."
                    : "The request could not be processed.";
        };
    }
}
