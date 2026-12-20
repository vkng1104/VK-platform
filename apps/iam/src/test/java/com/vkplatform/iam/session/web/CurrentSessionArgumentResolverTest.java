package com.vkplatform.iam.session.web;

import com.vkplatform.iam.session.domain.SessionFailure;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.context.request.ServletWebRequest;

import java.security.Principal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CurrentSessionArgumentResolverTest {
    private static final UUID ACCOUNT_ID = UUID.fromString("018f4b8a-1111-7000-8000-000000000001");
    private static final UUID SESSION_ID = UUID.fromString("018f4b8a-2222-7000-8000-000000000002");
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");

    private final CurrentSessionArgumentResolver resolver = new CurrentSessionArgumentResolver();

    @Test
    void supportsOnlyCurrentSessionParameters() throws NoSuchMethodException {
        assertThat(resolver.supportsParameter(parameter("withSession", CurrentSession.class))).isTrue();
        assertThat(resolver.supportsParameter(parameter("withId", UUID.class))).isFalse();
    }

    @Test
    void readsAccountFromSubjectAndSessionFromSid() throws NoSuchMethodException {
        CurrentSession session = resolve(token(ACCOUNT_ID.toString(), SESSION_ID.toString()));

        assertThat(session).isEqualTo(new CurrentSession(ACCOUNT_ID, SESSION_ID));
    }

    @Test
    void rejectsMissingOrNonJwtPrincipals() {
        assertUnavailable(null);
        assertUnavailable(new UsernamePasswordAuthenticationToken("user", "secret"));
    }

    @Test
    void rejectsMalformedOrMissingClaims() {
        assertUnavailable(token(ACCOUNT_ID.toString(), "not-a-uuid"));
        assertUnavailable(token("not-a-uuid", SESSION_ID.toString()));
        assertUnavailable(token(ACCOUNT_ID.toString(), null));
    }

    private void assertUnavailable(Principal principal) {
        assertThatThrownBy(() -> resolve(principal))
                .isInstanceOfSatisfying(SessionFailure.class, failure ->
                        assertThat(failure.reason()).isEqualTo(SessionFailure.Reason.SESSION_UNAVAILABLE));
    }

    private CurrentSession resolve(Principal principal) throws NoSuchMethodException {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setUserPrincipal(principal);
        return resolver.resolveArgument(
                parameter("withSession", CurrentSession.class),
                null,
                new ServletWebRequest(request),
                null
        );
    }

    private static JwtAuthenticationToken token(String subject, String sid) {
        Jwt.Builder jwt = Jwt.withTokenValue("access-token")
                .header("alg", "RS256")
                .subject(subject)
                .issuedAt(NOW)
                .expiresAt(NOW.plusSeconds(300));
        if (sid != null) {
            jwt.claim("sid", sid);
        }
        return new JwtAuthenticationToken(jwt.build());
    }

    private static MethodParameter parameter(String method, Class<?> type) throws NoSuchMethodException {
        return new MethodParameter(Handlers.class.getDeclaredMethod(method, type), 0);
    }

    @SuppressWarnings("unused")
    private static final class Handlers {
        void withSession(CurrentSession session) {
        }

        void withId(UUID id) {
        }
    }
}
