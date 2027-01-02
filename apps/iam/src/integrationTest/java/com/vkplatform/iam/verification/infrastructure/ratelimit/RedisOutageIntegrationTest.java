package com.vkplatform.iam.verification.infrastructure.ratelimit;

import com.vkplatform.iam.verification.application.port.out.VerificationEmailSender;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** IAM with a Redis address where nothing listens. */
@SpringBootTest(properties = {
        "spring.data.redis.port=1",
        "iam.email.provider=gmail",
        "iam.email.otp-pepper=an-otp-pepper-with-at-least-32-bytes",
        "iam.email.rate-limit-secret=a-fingerprint-key-with-at-least-32-bytes",
        "iam.email.cleanup-enabled=false"
})
@AutoConfigureMockMvc
class RedisOutageIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private VerificationEmailSender sender;

    @Test
    void sendsNoCodesButStaysReady() throws Exception {
        jdbcTemplate.update("DELETE FROM iam_identity.email_verification_challenges");

        mockMvc.perform(post("/api/v1/authentication/challenges")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"reader@example.com\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("EMAIL_VERIFICATION_UNAVAILABLE"));

        verifyNoInteractions(sender);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM iam_identity.email_verification_challenges",
                Integer.class
        )).isZero();
        mockMvc.perform(get("/readyz")).andExpect(status().isOk());
    }
}
