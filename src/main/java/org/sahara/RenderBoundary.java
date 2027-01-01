package org.sahara;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Render terminates TLS and routes directly to Tomcat, without the Caddy sidecar. */
@Component
@Profile("render")
@Order(Ordered.HIGHEST_PRECEDENCE + 6)
class RenderBoundary extends OncePerRequestFilter {
    private static final Set<String> STATIC = Set.of("/", "/index.html", "/alerts.js");
    private final ApplicationAvailability availability;

    RenderBoundary(ApplicationAvailability availability) {
        this.availability = availability;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = request.getServletPath();
        if ("/healthz".equals(path) && "GET".equals(request.getMethod())) {
            response.setHeader("Cache-Control", "no-store");
            response.setStatus(availability.getReadinessState() == ReadinessState.ACCEPTING_TRAFFIC
                ? HttpServletResponse.SC_OK : HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        } else if (!STATIC.contains(path) && !path.startsWith("/assets/") && !path.startsWith("/api/")) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
        } else if (request.getContentLengthLong() > 16384 || request.getHeader("Transfer-Encoding") != null) {
            // All browser writes have a known size. Reject unbounded chunked requests at the edge.
            response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
        } else {
            chain.doFilter(request, response);
        }
    }
}
