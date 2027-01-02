package com.vkplatform.iam.session.infrastructure.config;

import com.vkplatform.iam.platform.web.VisitorAddress;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Accepts the visitor's address from the web server, which proves itself with its credentials.
 * It rejects nobody: without valid credentials the caller's own address counts, as if the header
 * had not been sent.
 */
final class VisitorAddressFilter extends OncePerRequestFilter {
    static final String HEADER = "X-Visitor-Address";

    private static final Logger LOGGER = LoggerFactory.getLogger(VisitorAddressFilter.class);

    private final SessionProperties properties;

    VisitorAddressFilter(SessionProperties properties) {
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String address = request.getHeader(HEADER);
        if (BffCredentials.present(request, properties)) {
            VisitorAddress.vouch(request, VisitorAddress.parse(address));
        } else if (address != null) {
            LOGGER.warn("Ignored a visitor address sent without valid BFF credentials");
        }
        filterChain.doFilter(request, response);
    }
}
