package com.vkplatform.iam.session.infrastructure.config;

import com.vkplatform.iam.platform.web.RequestContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;

final class BffClientAuthenticationFilter extends OncePerRequestFilter {
    private final SessionProperties properties;
    private final BffSessionOperation operation;

    BffClientAuthenticationFilter(
            SessionProperties properties,
            BffSessionOperation operation
    ) {
        this.properties = properties;
        this.operation = operation;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (!operation.method().equals(request.getMethod()) || !operation.path().equals(request.getRequestURI())) {
            reject(response, request, HttpServletResponse.SC_FORBIDDEN, "BFF_OPERATION_NOT_ALLOWED");
            return;
        }
        if (!trustedBrowserContext(request)) {
            reject(response, request, HttpServletResponse.SC_FORBIDDEN, "UNTRUSTED_REQUEST_ORIGIN");
            return;
        }
        if (!BffCredentials.present(request, properties)) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"iam-bff\"");
            reject(response, request, HttpServletResponse.SC_UNAUTHORIZED, "BFF_AUTHENTICATION_REQUIRED");
            return;
        }
        filterChain.doFilter(request, response);
    }

    private boolean trustedBrowserContext(HttpServletRequest request) {
        if ("cross-site".equalsIgnoreCase(request.getHeader("Sec-Fetch-Site"))) {
            return false;
        }
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (origin == null || origin.isBlank()) {
            return true;
        }
        try {
            URI supplied = URI.create(origin);
            URI trusted = properties.bffOrigin();
            return supplied.getScheme() != null
                    && supplied.getHost() != null
                    && supplied.getScheme().equalsIgnoreCase(trusted.getScheme())
                    && supplied.getHost().equalsIgnoreCase(trusted.getHost())
                    && effectivePort(supplied) == effectivePort(trusted)
                    && (supplied.getPath().isEmpty() || "/".equals(supplied.getPath()))
                    && supplied.getQuery() == null
                    && supplied.getFragment() == null;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static int effectivePort(URI value) {
        if (value.getPort() >= 0) {
            return value.getPort();
        }
        return "https".equalsIgnoreCase(value.getScheme()) ? 443 : 80;
    }

    private static void reject(
            HttpServletResponse response,
            HttpServletRequest request,
            int status,
            String code
    ) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.getWriter().write("{\"code\":\"" + code + "\","
                + "\"message\":\"The trusted BFF request could not be authenticated.\","
                + "\"request_id\":\"" + RequestContext.requestId(request) + "\","
                + "\"retryable\":false}");
    }
}
