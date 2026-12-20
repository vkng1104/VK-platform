package com.vkplatform.iam.session.infrastructure.config;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.vkplatform.iam.session.application.port.out.IamSecurityTelemetry;
import com.vkplatform.iam.session.application.port.out.OperatorOperationRepository;
import com.vkplatform.iam.session.application.port.out.SigningKeyEventRepository;
import com.vkplatform.iam.session.application.port.out.SigningKeyFactory;
import com.vkplatform.iam.session.application.port.out.SigningKeyOperationGuardRepository;
import com.vkplatform.iam.session.application.port.out.SigningKeyProtector;
import com.vkplatform.iam.session.application.port.out.SigningKeyRepository;
import com.vkplatform.iam.session.application.service.SigningKeyLifecycleService;
import com.vkplatform.iam.session.application.service.SigningKeyLookupService;
import com.vkplatform.iam.session.infrastructure.crypto.AesGcmSigningKeyProtector;
import com.vkplatform.iam.session.infrastructure.crypto.SigningKeyProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.security.SecureRandom;
import java.time.Clock;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "iam.oauth.enabled", havingValue = "true")
public class OAuthSigningConfiguration {
    @Bean
    SigningKeyLookupService signingKeyLookupService(SigningKeyRepository keys, Clock clock) {
        return new SigningKeyLookupService(keys, clock);
    }

    @Bean
    SigningKeyLifecycleService signingKeyLifecycleService(
            SigningKeyOperationGuardRepository guard,
            SigningKeyRepository keys,
            SigningKeyEventRepository events,
            OperatorOperationRepository completedOperations,
            SigningKeyProtector protector,
            SigningKeyFactory factory,
            OAuthAuthorizationProperties authorization,
            SigningKeyProperties properties,
            IamSecurityTelemetry telemetry,
            Clock clock
    ) {
        return new SigningKeyLifecycleService(
                guard, keys, events, completedOperations, protector, factory,
                authorization.accessTokenTtl().plus(properties.publicationSafetyOverlap()), telemetry, clock
        );
    }

    @Bean
    SigningKeyProtector signingKeyProtector(
            SigningKeyProperties properties,
            SecureRandom random
    ) {
        return new AesGcmSigningKeyProtector(
                properties.protectionVersion(),
                AesGcmSigningKeyProtector.parseProtectionKeys(properties.protectionKeys()),
                random
        );
    }

    @Bean
    JWKSource<SecurityContext> oauthPublicJwkSource(
            SigningKeyProvider signingKeys,
            OAuthProperties oauth,
            OAuthAuthorizationProperties authorization
    ) {
        if (oauth.jwksCacheTtl().compareTo(authorization.accessTokenTtl()) > 0) {
            throw new IllegalStateException(
                    "IAM_OAUTH_JWKS_CACHE_TTL cannot exceed IAM_OAUTH_ACCESS_TOKEN_TTL"
            );
        }
        return (selector, context) -> signingKeys.selectPublishedKeys(selector);
    }

    @Bean
    JwtEncoder oauthJwtEncoder(SigningKeyProvider signingKeys) {
        // Nimbus derives kid from the selected key in the same lookup used to sign.
        return new NimbusJwtEncoder((selector, context) -> signingKeys.selectSigningKey(selector));
    }

    @Bean
    JwtDecoder oauthJwtDecoder(
            JWKSource<SecurityContext> jwkSource,
            OAuthAuthorizationProperties properties
    ) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSource(jwkSource).build();
        OAuth2TokenValidator<Jwt> audience = token -> token.getAudience().contains(properties.audience())
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error(
                        "invalid_token",
                        "The required audience is missing.",
                        null
                ));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(properties.issuer().toString()),
                audience
        ));
        return decoder;
    }
}
