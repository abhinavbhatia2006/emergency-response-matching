package org.sahara;

import io.micrometer.common.KeyValues;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.server.observation.*;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE+5)
class RequestTracing extends OncePerRequestFilter {
    private static final Logger log=LoggerFactory.getLogger(RequestTracing.class);
    private final ObjectProvider<Tracer> tracing;

    RequestTracing(ObjectProvider<Tracer> tracing) { this.tracing=tracing; }

    @Bean
    static ServerRequestObservationConvention privateRoutes() {
        return new DefaultServerRequestObservationConvention() {
            @Override
            public KeyValues getHighCardinalityKeyValues(ServerRequestObservationContext context) {
                // A literal URL can contain usernames or coordinates.
                return KeyValues.empty();
            }
        };
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)
            throws IOException,ServletException {
        var tracer=tracing.getIfAvailable();
        var span=tracer==null?null:tracer.currentSpan();
        String id=span==null ? UUID.randomUUID().toString().replace("-","") : span.context().traceId();
        response.setHeader("X-Trace-Id",id);
        long start=System.nanoTime();
        try {
            chain.doFilter(request,response);
        } finally {
            long ms=(System.nanoTime()-start)/1_000_000;
            if (!request.isAsyncStarted() && (ms>1000 || response.getStatus()>=500))
                log.atWarn().addKeyValue("correlation",id).addKeyValue("duration_ms",ms)
                    .addKeyValue("status",response.getStatus()).log("Slow or failed request");
        }
    }
}
