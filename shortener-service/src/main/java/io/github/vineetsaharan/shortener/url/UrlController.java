package io.github.vineetsaharan.shortener.url;

import io.github.vineetsaharan.shortener.auth.CurrentUser;
import io.github.vineetsaharan.shortener.url.UrlDtos.CreateUrlRequest;
import io.github.vineetsaharan.shortener.url.UrlDtos.CreateUrlResponse;
import io.github.vineetsaharan.shortener.url.UrlDtos.UrlSummary;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;

@RestController
public class UrlController {

    private final UrlService service;

    public UrlController(UrlService service) {
        this.service = service;
    }

    @PostMapping("/urls")
    public ResponseEntity<CreateUrlResponse> create(@Valid @RequestBody CreateUrlRequest request,
                                                    @AuthenticationPrincipal Jwt jwt) {
        CreateUrlResponse response = service.create(request.longUrl(), request.customAlias(), request.expirationDate(),
                CurrentUser.idOrNull(jwt));
        return ResponseEntity.created(URI.create(response.shortUrl())).body(response);
    }

    @GetMapping("/urls")
    public List<UrlSummary> listMine(@AuthenticationPrincipal Jwt jwt) {
        return service.listOwned(CurrentUser.requireId(jwt));
    }

    @DeleteMapping("/urls/{shortCode}")
    public ResponseEntity<Void> delete(@PathVariable String shortCode, @AuthenticationPrincipal Jwt jwt) {
        service.delete(shortCode, CurrentUser.requireId(jwt));
        return ResponseEntity.noContent().build();
    }
}
