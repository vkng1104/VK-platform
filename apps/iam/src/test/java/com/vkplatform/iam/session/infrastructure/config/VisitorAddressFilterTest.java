package com.vkplatform.iam.session.infrastructure.config;

import com.vkplatform.iam.platform.web.VisitorAddress;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.net.URI;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class VisitorAddressFilterTest {
    private static final String SECRET = "trusted-bff-secret-with-32-characters";

    private final VisitorAddressFilter filter = new VisitorAddressFilter(new SessionProperties(
            true,
            "vk-platform-bff",
            SECRET,
            URI.create("https://web.example.test"),
            Duration.ofDays(30),
            "VK_IAM_SESSION",
            true
    ));

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "trusted caller, vk-platform-bff, " + SECRET + ", 203.0.113.7, 203.0.113.7",
            "trusted caller without an address, vk-platform-bff, " + SECRET + ", ,",
            "trusted caller with an invalid address, vk-platform-bff, " + SECRET + ", unknown,",
            "wrong secret, vk-platform-bff, wrong-secret, 203.0.113.7, 198.51.100.9",
            "wrong client, another-client, " + SECRET + ", 203.0.113.7, 198.51.100.9",
            "no credentials, , , 203.0.113.7, 198.51.100.9",
            "no credentials and no address, , , , 198.51.100.9"
    })
    void decidesWhichAddressCounts(
            String description, String clientId, String secret, String sent, String counted
    ) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("198.51.100.9");
        if (clientId != null) {
            request.addHeader(HttpHeaders.AUTHORIZATION, "Basic " + HttpHeaders.encodeBasicAuth(clientId, secret, null));
        }
        if (sent != null) {
            request.addHeader(VisitorAddressFilter.HEADER, sent);
        }
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest()).isSameAs(request);
        assertThat(VisitorAddress.of(request)).isEqualTo(counted);
    }
}
