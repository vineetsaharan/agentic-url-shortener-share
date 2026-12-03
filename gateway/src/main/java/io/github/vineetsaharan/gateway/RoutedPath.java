package io.github.vineetsaharan.gateway;

import org.springframework.http.server.PathContainer;
import org.springframework.http.server.reactive.ServerHttpRequest;

/**
 * The address of a request as the router reads it: percent-encoding decoded and {@code ;name=value} parts left out. A check
 * that compares the raw text instead can be skipped by spelling {@code /auth/login} as {@code /%61uth/login}, which is still
 * routed to sign-in. Every filter that decides something from the path must take it from here.
 */
final class RoutedPath {

    private RoutedPath() {
    }

    static String of(ServerHttpRequest request) {
        StringBuilder path = new StringBuilder();
        for (PathContainer.Element element : request.getPath().pathWithinApplication().elements()) {
            path.append(element instanceof PathContainer.PathSegment segment ? segment.valueToMatch() : element.value());
        }
        return path.toString();
    }
}
