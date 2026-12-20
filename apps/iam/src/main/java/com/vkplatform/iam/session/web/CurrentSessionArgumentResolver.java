package com.vkplatform.iam.session.web;

import com.vkplatform.iam.session.domain.SessionFailure;
import org.springframework.core.MethodParameter;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import java.util.UUID;

/**
 * Builds a {@link CurrentSession} from the request's verified bearer token: {@code sub} is the
 * account and {@code sid} the session. The token's signature and claims are already checked by
 * the security filter chain; whether the session is still usable is checked by the service.
 */
public class CurrentSessionArgumentResolver implements HandlerMethodArgumentResolver {
    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return CurrentSession.class.equals(parameter.getParameterType());
    }

    @Override
    public CurrentSession resolveArgument(
            MethodParameter parameter,
            ModelAndViewContainer mavContainer,
            NativeWebRequest webRequest,
            WebDataBinderFactory binderFactory
    ) {
        if (!(webRequest.getUserPrincipal() instanceof JwtAuthenticationToken authentication)) {
            throw SessionFailure.sessionUnavailable();
        }
        Jwt token = authentication.getToken();
        try {
            return new CurrentSession(
                    UUID.fromString(token.getSubject()),
                    UUID.fromString(token.getClaimAsString("sid"))
            );
        } catch (RuntimeException exception) {
            throw SessionFailure.sessionUnavailable();
        }
    }
}
