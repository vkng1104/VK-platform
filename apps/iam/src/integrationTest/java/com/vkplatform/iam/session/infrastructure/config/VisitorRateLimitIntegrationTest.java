package com.vkplatform.iam.session.infrastructure.config;

import com.vkplatform.iam.verification.application.port.out.VerificationEmailSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Sends real requests through the filters, the controllers and the limits that count visitors. */
@SpringBootTest(properties = {
        "iam.session.enabled=true",
        "iam.session.bff-client-id=vk-platform-bff",
        "iam.session.bff-client-secret=bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
        "iam.oauth.enabled=false",
        "iam.email.provider=gmail",
        "iam.email.otp-pepper=an-otp-pepper-with-at-least-32-bytes",
        "iam.email.rate-limit-secret=a-fingerprint-key-with-at-least-32-bytes",
        "iam.email.cleanup-enabled=false"
})
@AutoConfigureMockMvc
class VisitorRateLimitIntegrationTest {
    private static final String SIGN_IN = "/api/v1/authentication/challenges";
    private static final String CV_ACCESS = "/api/v1/email-verifications";
    private static final String SECRET = "b".repeat(32);
    private static final int VISITOR_LIMIT = 10;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redis;

    @MockitoBean
    private VerificationEmailSender sender;

    @BeforeEach
    void resetLimitsAndChallenges() {
        redis.delete(redis.keys("iam:verification:*"));
        jdbcTemplate.update("DELETE FROM iam_identity.email_verification_challenges");
    }

    @Test
    void oneVisitorCannotUseUpAnothersLimit() throws Exception {
        for (int index = 0; index < VISITOR_LIMIT; index++) {
            String path = index % 2 == 0 ? SIGN_IN : CV_ACCESS;
            assertThat(start(path, SECRET, "203.0.113.7")).isEqualTo(202);
        }

        assertThat(start(SIGN_IN, SECRET, "203.0.113.7")).isEqualTo(429);
        assertThat(start(CV_ACCESS, SECRET, "203.0.113.7")).isEqualTo(429);
        verify(sender, times(VISITOR_LIMIT)).send(any(), any(), any());
        assertThat(start(SIGN_IN, SECRET, "203.0.113.8")).isEqualTo(202);
        assertThat(start(SIGN_IN, SECRET, null)).isEqualTo(202);
    }

    @Test
    void anUntrustedCallerCannotChooseItsAddress() throws Exception {
        for (int index = 0; index < VISITOR_LIMIT; index++) {
            assertThat(start(SIGN_IN, "wrong-secret", "203.0.113." + index)).isEqualTo(202);
        }

        assertThat(start(SIGN_IN, "wrong-secret", "203.0.113.99")).isEqualTo(429);
    }

    private int start(String path, String secret, String visitorAddress) throws Exception {
        String email = UUID.randomUUID() + "@example.com";
        MockHttpServletRequestBuilder request = post(path)
                .with(httpBasic("vk-platform-bff", secret))
                .contentType(MediaType.APPLICATION_JSON)
                .content(path.equals(SIGN_IN)
                        ? "{\"email\":\"%s\"}".formatted(email)
                        : "{\"email\":\"%s\",\"purpose\":\"restricted_resource_access\"}".formatted(email));
        if (visitorAddress != null) {
            request.header(VisitorAddressFilter.HEADER, visitorAddress);
        }
        return mockMvc.perform(request).andReturn().getResponse().getStatus();
    }
}
