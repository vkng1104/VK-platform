package com.vkplatform.iam.session.infrastructure.config;

import com.vkplatform.iam.session.application.port.out.IamSecurityTelemetry;
import com.vkplatform.iam.session.application.port.out.OAuthClientEventRepository;
import com.vkplatform.iam.session.application.port.out.OAuthClientOperationGuardRepository;
import com.vkplatform.iam.session.application.port.out.OAuthClientRepository;
import com.vkplatform.iam.session.application.port.out.OperatorOperationRepository;
import com.vkplatform.iam.session.application.service.OAuthClientCredentialService;
import com.vkplatform.iam.session.application.service.OAuthClientRegistrationService;
import com.vkplatform.iam.session.application.service.OAuthClientRegistrationService.DesiredClient;
import com.vkplatform.iam.session.domain.OAuthClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;

import java.time.Clock;
import java.util.Set;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "iam.oauth.enabled", havingValue = "true")
public class OAuthClientConfiguration {
    @Bean
    OAuthClientCredentialService oauthClientCredentialService(
            OAuthClientOperationGuardRepository guard,
            OAuthClientRepository clients,
            OAuthClientEventRepository events,
            OperatorOperationRepository operations,
            PasswordEncoder passwords,
            IamSecurityTelemetry telemetry,
            Clock clock
    ) {
        return new OAuthClientCredentialService(
                guard, clients, events, operations, passwords::encode, telemetry, clock
        );
    }

    @Bean
    OAuthClientRegistrationService oauthClientRegistrationService(
            OAuthClientOperationGuardRepository guard,
            OAuthClientRepository clients,
            OAuthClientEventRepository events,
            OperatorOperationRepository operations,
            PasswordEncoder passwords,
            SessionProperties sessions,
            OAuthAuthorizationProperties authorization,
            OAuthClientProperties properties,
            Clock clock
    ) {
        OAuthClient.Profile bff = new OAuthClient.Profile(
                "bff:" + sessions.bffClientId(), sessions.bffClientId(), "VK Platform web BFF",
                Set.of("client_secret_basic"), Set.of("authorization_code", "refresh_token"),
                Set.of(authorization.bffRedirectUri().toString()), Set.of(), Set.of("api.access"),
                ClientSettings.builder().requireProofKey(true).requireAuthorizationConsent(false).build().getSettings(),
                TokenSettings.builder()
                        .authorizationCodeTimeToLive(authorization.authorizationCodeTtl())
                        .accessTokenTimeToLive(authorization.accessTokenTtl())
                        .refreshTokenTimeToLive(authorization.refreshTokenTtl())
                        .reuseRefreshTokens(false).build().getSettings()
        );
        OAuthClient.Profile service = new OAuthClient.Profile(
                "service:" + properties.serviceClientId(), properties.serviceClientId(), "VK Platform API service",
                Set.of("client_secret_basic"), Set.of("client_credentials"),
                Set.of(), Set.of(), properties.parsedServiceScopes(),
                ClientSettings.builder().build().getSettings(),
                TokenSettings.builder().accessTokenTimeToLive(authorization.accessTokenTtl()).build().getSettings()
        );
        return new OAuthClientRegistrationService(
                guard, clients, events, operations, passwords::encode,
                new DesiredClient("bff:", bff, sessions.bffClientSecret()),
                new DesiredClient("service:", service, properties.serviceBootstrapSecret()), clock
        );
    }
}
