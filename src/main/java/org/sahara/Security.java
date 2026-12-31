package org.sahara;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
class Security {
    static final String COOKIE = "sahara_session";

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static boolean enroll(boolean secure,String role,boolean configured) {
        return secure && !configured && ("ADMIN".equals(role) || "DISPATCHER".equals(role));
    }

    @Bean
    BCryptPasswordEncoder encoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    SecurityFilterChain chain(HttpSecurity http, JdbcTemplate db,
                               @Value("${SAHARA_METRICS_TOKEN:}") String scrapeToken,
                               @Value("${sahara.secure-cookies}") boolean secure,
                               @Value("${AUTH_CONCURRENCY:8}") int authConcurrency) throws Exception {
        return http.sessionManagement(c -> c.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .formLogin(c -> c.disable()).httpBasic(c -> c.disable()).logout(c -> c.disable())
            .requestCache(c -> c.disable())
            // A custom header is required on every write. Cross-origin preflights are denied.
            .csrf(c -> c.disable()).cors(c -> c.disable())
            .headers(h -> h.contentSecurityPolicy(c -> c.policyDirectives(
                "default-src 'self'; img-src 'self' data: https://tile.openstreetmap.org; style-src 'self' 'unsafe-inline'; object-src 'none'; frame-ancestors 'none'; base-uri 'none'")))
            .exceptionHandling(c -> c.authenticationEntryPoint((req,res,e) -> res.setStatus(401)))
            .authorizeHttpRequests(c -> c
                .dispatcherTypeMatchers(DispatcherType.ERROR, DispatcherType.ASYNC).permitAll()
                .requestMatchers(HttpMethod.GET, "/", "/index.html", "/alerts.js", "/assets/**", "/actuator/health/**").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/session", "/api/register","/api/recover","/api/forgot").permitAll()
                .requestMatchers(HttpMethod.GET,"/api/mail").permitAll()
                .requestMatchers(HttpMethod.GET,"/actuator/prometheus").hasAnyRole("ADMIN","METRICS")
                .requestMatchers("/api/team/**").hasRole("ADMIN")
                .requestMatchers("/api/session","/api/password","/api/account/protection",
                    "/api/account/authenticator","/api/account/authenticator/confirm").authenticated()
                .requestMatchers("/api/maps","/api/account/**")
                    .hasAnyRole("ADMIN","DISPATCHER","OBSERVER","REQUESTER","PROVIDER")
                .requestMatchers("/api/mine/requests/**").hasRole("REQUESTER")
                .requestMatchers("/api/mine/supplies/**").hasRole("PROVIDER")
                .requestMatchers("/api/mine/**").hasAnyRole("REQUESTER","PROVIDER")
                .requestMatchers("/api/review/**").hasAnyRole("ADMIN","DISPATCHER")
                .requestMatchers(HttpMethod.GET, "/api/**").hasAnyRole("ADMIN","DISPATCHER","OBSERVER")
                .requestMatchers(HttpMethod.POST, "/api/**").hasAnyRole("ADMIN","DISPATCHER")
                .anyRequest().denyAll())
            .addFilterBefore(new SessionFilter(db,scrapeToken,secure,authConcurrency), AnonymousAuthenticationFilter.class)
            .build();
    }

    private static class SessionFilter extends OncePerRequestFilter {
        private final JdbcTemplate db;
        private final byte[] metrics;
        private final boolean secure;
        private final java.util.concurrent.Semaphore authSlots;
        SessionFilter(JdbcTemplate db,String scrapeToken,boolean secure,int limit) {
            if (limit<1 || limit>128) throw new IllegalArgumentException("Invalid authentication capacity");
            this.authSlots=new java.util.concurrent.Semaphore(limit);
            this.secure=secure;
            this.db = db;
            if (!scrapeToken.isEmpty() && !scrapeToken.matches("[a-zA-Z0-9_-]{32,128}"))
                throw new IllegalArgumentException("Invalid metrics token format");
            metrics=scrapeToken.isEmpty() ? null : ("Bearer "+scrapeToken).getBytes(StandardCharsets.UTF_8);
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                        FilterChain chain) throws IOException, ServletException {
            String path=request.getServletPath();
            if (path.startsWith("/api/")) {
                response.setHeader("Sahara-API-Version","1");
                String version=request.getHeader("Sahara-API-Version");
                if (version!=null && !"1".equals(version)) {
                    response.setStatus(406);
                    return;
                }
            }
            boolean bounded="POST".equals(request.getMethod()) &&
                (path.startsWith("/api/account/") || Set.of("/api/session","/api/register","/api/password",
                    "/api/team","/api/recover","/api/forgot").contains(path));
            if (bounded && !authSlots.tryAcquire()) {
                response.setHeader("Retry-After","2");
                response.setStatus(503);
                return;
            }
            try {
                authenticate(request,response,chain);
            } catch (org.springframework.dao.DataAccessResourceFailureException |
                     org.springframework.dao.TransientDataAccessException unavailable) {
                // Session and rate-limit lookups run before controller advice.
                if (response.isCommitted()) throw unavailable;
                response.setHeader("Retry-After","3");
                response.setStatus(503);
            } finally {
                if (bounded) authSlots.release();
            }
        }

        private void authenticate(HttpServletRequest request,HttpServletResponse response,FilterChain chain)
                throws IOException,ServletException {
            if (!request.getMethod().equals("GET") && !"1".equals(request.getHeader("X-Sahara"))) {
                response.setStatus(403);
                return;
            }
            String path=request.getServletPath();
            if (request.getMethod().equals("POST") && (path.equals("/api/recover")
                    || path.startsWith("/api/account/") || path.equals("/api/password") || path.equals("/api/forgot"))) {
                try {
                    Accounts.limit(db,"protection:"+request.getRemoteAddr(),20);
                } catch (Failure ex) {
                    response.setHeader("Retry-After","60");
                    response.setStatus(ex.status);
                    return;
                }
            }
            if (request.getContentLengthLong() > 16384) {
                response.setStatus(413);
                return;
            }
            if (metrics!=null && request.getMethod().equals("GET") && path.equals("/actuator/prometheus")) {
                String header=request.getHeader("Authorization");
                if (header!=null && MessageDigest.isEqual(metrics,header.getBytes(StandardCharsets.UTF_8))) {
                    var scrape=UsernamePasswordAuthenticationToken.authenticated(
                        "metrics",null,List.of(new SimpleGrantedAuthority("ROLE_METRICS")));
                    SecurityContextHolder.getContext().setAuthentication(scrape);
                    chain.doFilter(request,response);
                    return;
                }
            }
            if (request.getCookies() != null) {
                for (Cookie c : request.getCookies()) {
                    if (!COOKIE.equals(c.getName())) continue;
                    db.query("""
                        SELECT o.login,o.role,a.login IS NOT NULL FROM sessions s JOIN operators o USING(login)
                        LEFT JOIN authenticators a ON a.login=o.login AND a.pending_until IS NULL
                        WHERE digest=? AND expires_at>now() AND o.enabled
                        """, (org.springframework.jdbc.core.RowCallbackHandler) r -> {
                            String role=enroll(secure,r.getString(2),r.getBoolean(3))?"ENROLL":r.getString(2);
                            var token = UsernamePasswordAuthenticationToken.authenticated(
                                r.getString(1), null, List.of(new SimpleGrantedAuthority("ROLE_"+role)));
                            SecurityContextHolder.getContext().setAuthentication(token);
                        }, digest(c.getValue()));
                    break;
                }
            }
            chain.doFilter(request, response);
        }
    }
}
