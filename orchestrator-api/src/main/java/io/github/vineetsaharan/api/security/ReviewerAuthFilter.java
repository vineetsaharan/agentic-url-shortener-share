package io.github.vineetsaharan.api.security;

import tools.jackson.databind.ObjectMapper;
import io.github.vineetsaharan.api.common.Problems;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.IOException;
import java.util.Optional;

/**
 * Every call under {@code /api} must carry a reviewer's bearer token. The reviewer's name goes on the request and is
 * the only identity the controllers use; nothing a caller puts in a body can change it.
 */
@Component
public class ReviewerAuthFilter extends OncePerRequestFilter {

    public static final String REVIEWER_ATTRIBUTE = "orchestrator.reviewer";
    private static final String PREFIX = "Bearer ";
    private static final PathPattern API = PathPatternParser.defaultInstance.parse("/api/**");

    private final ReviewerDirectory directory;
    private final ObjectMapper mapper;

    public ReviewerAuthFilter(ReviewerDirectory directory, ObjectMapper mapper) {
        this.directory = directory;
        this.mapper = mapper;
    }

    /**
     * Matched with the router's own matcher, which reads an address decoded and without {@code ;name=value} parts. Comparing
     * the raw text let {@code /%61pi/runs} past this check and still reach the controller.
     */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !API.matches(PathContainer.parsePath(path));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        Optional<String> reviewer = header != null && header.startsWith(PREFIX)
                ? directory.authenticate(header.substring(PREFIX.length()).trim())
                : Optional.empty();
        if (reviewer.isEmpty()) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            Problems.write(response, mapper, HttpStatus.UNAUTHORIZED, "Authentication required",
                    "Send a reviewer access token as 'Authorization: Bearer <token>'.");
            return;
        }
        request.setAttribute(REVIEWER_ATTRIBUTE, reviewer.get());
        chain.doFilter(request, response);
    }
}
