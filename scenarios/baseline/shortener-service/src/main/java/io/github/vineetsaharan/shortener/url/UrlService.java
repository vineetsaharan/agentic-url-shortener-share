package io.github.vineetsaharan.shortener.url;

import io.github.vineetsaharan.shortener.analytics.ClickStore;
import io.github.vineetsaharan.shortener.common.ApiException;
import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import io.github.vineetsaharan.shortener.url.UrlDtos.CreateUrlResponse;
import io.github.vineetsaharan.shortener.url.UrlDtos.UrlSummary;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@Service
public class UrlService {

    /** Generated codes are checked against the table too, because an alias may already have taken the same text. */
    private static final int MAX_GENERATION_ATTEMPTS = 5;

    private final ShortUrlRepository repository;
    private final ClickStore clicks;
    private final CodeGenerator codes;
    private final UrlValidator validator;
    private final UrlResolver resolver;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final String baseUrl;
    private final Counter created;

    public UrlService(ShortUrlRepository repository, ClickStore clicks, CodeGenerator codes, UrlValidator validator,
                      UrlResolver resolver, PlatformTransactionManager transactionManager, Clock clock,
                      ShortenerProperties properties, MeterRegistry meters) {
        this.repository = repository;
        this.clicks = clicks;
        this.codes = codes;
        this.validator = validator;
        this.resolver = resolver;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.baseUrl = properties.baseUrl().replaceAll("/+$", "");
        // Not "...created": Prometheus reserves the _created suffix, so Micrometer would drop it from the name.
        this.created = meters.counter("shortener.urls.shortened");
    }

    public CreateUrlResponse create(String longUrl, String customAlias, Instant expiresAt, Long ownerId) {
        String target = validator.validateLongUrl(longUrl);
        if (expiresAt != null) {
            validator.validateExpiry(expiresAt);
        }
        boolean hasAlias = customAlias != null && !customAlias.isBlank();
        if (hasAlias) {
            validator.validateAlias(customAlias);
        }

        ShortUrl saved = hasAlias
                ? persistAlias(customAlias, target, ownerId, expiresAt)
                : persistGenerated(target, ownerId, expiresAt);

        resolver.evict(saved.getShortCode());
        created.increment();
        return new CreateUrlResponse(baseUrl + "/" + saved.getShortCode(), saved.getExpiresAt());
    }

    public List<UrlSummary> listOwned(Long ownerId) {
        List<ShortUrl> urls = repository.findByOwnerIdOrderByCreatedAtDesc(ownerId);
        Map<String, Long> totals = clicks.totals(urls.stream().map(ShortUrl::getShortCode).toList());
        return urls.stream()
                .map(url -> new UrlSummary(url.getShortCode(), url.getLongUrl(), url.getCreatedAt(), url.getExpiresAt(),
                        totals.getOrDefault(url.getShortCode(), 0L)))
                .toList();
    }

    /** The link if it exists and belongs to the caller; 404 if absent, 403 if it is someone else's or anonymous. */
    public ShortUrl getOwned(String shortCode, Long requesterId) {
        ShortUrl url = repository.findByShortCode(shortCode)
                .orElseThrow(() -> ApiException.notFound("No short URL with code '" + shortCode + "'."));
        if (url.getOwnerId() == null || !url.getOwnerId().equals(requesterId)) {
            throw ApiException.forbidden("You do not own this short URL.");
        }
        return url;
    }

    public void delete(String shortCode, Long requesterId) {
        ShortUrl url = getOwned(shortCode, requesterId);
        transactions.executeWithoutResult(status -> {
            clicks.deleteAll(shortCode);
            repository.delete(url);
        });
        resolver.evict(shortCode);
    }

    private ShortUrl persistAlias(String alias, String target, Long ownerId, Instant expiresAt) {
        if (repository.existsByShortCode(alias)) {
            throw ApiException.conflict("custom_alias '" + alias + "' is already taken.");
        }
        try {
            return insert(alias, target, ownerId, true, expiresAt);
        } catch (DataIntegrityViolationException raced) {
            // Lost a race with another request for the same alias; the unique index is the real guarantee.
            throw ApiException.conflict("custom_alias '" + alias + "' is already taken.");
        }
    }

    private ShortUrl persistGenerated(String target, Long ownerId, Instant expiresAt) {
        for (int attempt = 1; attempt <= MAX_GENERATION_ATTEMPTS; attempt++) {
            String code = codes.nextCode();
            if (repository.existsByShortCode(code)) {
                continue;
            }
            try {
                return insert(code, target, ownerId, false, expiresAt);
            } catch (DataIntegrityViolationException raced) {
                // An alias with the same text was created between the check and the insert; take the next code.
            }
        }
        throw new IllegalStateException("Could not allocate a unique short code after " + MAX_GENERATION_ATTEMPTS + " attempts");
    }

    private ShortUrl insert(String code, String target, Long ownerId, boolean alias, Instant expiresAt) {
        return transactions.execute(status -> {
            ShortUrl saved = repository.saveAndFlush(new ShortUrl(code, target, ownerId, alias, clock.instant(), expiresAt));
            clicks.initCounter(code);
            return saved;
        });
    }
}
