package com.vkplatform.iam.platform.web;

import jakarta.servlet.http.HttpServletRequest;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

/**
 * The address that per-visitor limits count. The web server calls IAM for every browser, so the
 * connection's own address is only right when nobody vouched for another one.
 */
public final class VisitorAddress {
    private static final String ATTRIBUTE = VisitorAddress.class.getName();
    private static final int IPV6_NETWORK_BYTES = 8;

    private VisitorAddress() {
    }

    /**
     * Records what a trusted caller said about its visitor. An empty value means the caller is
     * trusted but does not know the address, so no single visitor can be counted.
     */
    public static void vouch(HttpServletRequest request, Optional<String> address) {
        request.setAttribute(ATTRIBUTE, Objects.requireNonNull(address));
    }

    /** The address to count, or null when a trusted caller does not know it. */
    public static String of(HttpServletRequest request) {
        if (request.getAttribute(ATTRIBUTE) instanceof Optional<?> vouched) {
            return (String) vouched.orElse(null);
        }
        String peer = request.getRemoteAddr();
        return parse(peer).orElse(peer);
    }

    /**
     * Reads an IP address without a DNS lookup. IPv6 addresses are cut to their first 64 bits,
     * because one home or server usually controls that whole range. An IPv4 address written as
     * IPv6 becomes plain IPv4.
     */
    public static Optional<String> parse(String value) {
        if (value == null) {
            return Optional.empty();
        }
        try {
            InetAddress address = InetAddress.ofLiteral(value.strip());
            if (address instanceof Inet6Address) {
                byte[] network = address.getAddress();
                Arrays.fill(network, IPV6_NETWORK_BYTES, network.length, (byte) 0);
                address = InetAddress.getByAddress(network);
            }
            return Optional.of(address.getHostAddress());
        } catch (IllegalArgumentException | UnknownHostException exception) {
            return Optional.empty();
        }
    }
}
