package com.vkplatform.iam.session.infrastructure.config;

import com.vkplatform.iam.session.application.service.OAuthTokenLifecycleService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationServerMetadataClaimNames;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientCredentialsAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientCredentialsAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientCredentialsAuthenticationValidator;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.Set;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
        name = {"iam.oauth.enabled", "iam.session.enabled"},
        havingValue = "true"
)
public class OAuthAuthorizationServerConfiguration {
    private static final Set<String> REFUSED_ENDPOINT_CLAIMS = Set.of(
            OAuth2AuthorizationServerMetadataClaimNames.INTROSPECTION_ENDPOINT,
            OAuth2AuthorizationServerMetadataClaimNames.INTROSPECTION_ENDPOINT_AUTH_METHODS_SUPPORTED,
            OAuth2AuthorizationServerMetadataClaimNames.REVOCATION_ENDPOINT,
            OAuth2AuthorizationServerMetadataClaimNames.REVOCATION_ENDPOINT_AUTH_METHODS_SUPPORTED
    );

    @Bean
    @Order(1)
    SecurityFilterChain authorizationServerSecurityFilterChain(
            HttpSecurity http,
            RegisteredClientRepository clients,
            OAuth2AuthorizationService authorizations,
            AuthorizationServerSettings settings,
            SecurityContextRepository securityContexts,
            OAuthAuthorizationProperties authorizationProperties,
            OAuthProperties oauthProperties,
            PlatformTransactionManager transactionManager
    ) throws Exception {
        OAuth2AuthorizationServerConfigurer authorizationServer =
                new OAuth2AuthorizationServerConfigurer();
        http
                .securityMatcher(authorizationServer.getEndpointsMatcher())
                .with(authorizationServer, server -> server
                        .registeredClientRepository(clients)
                        .authorizationService(authorizations)
                        .authorizationServerSettings(settings)
                        .tokenEndpoint(endpoint -> endpoint.authenticationProviders(providers -> providers.stream()
                                .filter(OAuth2ClientCredentialsAuthenticationProvider.class::isInstance)
                                .map(OAuth2ClientCredentialsAuthenticationProvider.class::cast)
                                .forEach(OAuthAuthorizationServerConfiguration::requireExplicitScope)))
                        .authorizationServerMetadataEndpoint(endpoint -> endpoint
                                .authorizationServerMetadataCustomizer(metadata -> metadata
                                        .claims(claims -> claims.keySet().removeAll(REFUSED_ENDPOINT_CLAIMS))
                                )
                        )
                )
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/.well-known/oauth-authorization-server").permitAll()
                        // No client needs these. Sending a used refresh token to either one would
                        // end its session as if the token had been stolen.
                        .requestMatchers(
                                settings.getTokenIntrospectionEndpoint(),
                                settings.getTokenRevocationEndpoint()
                        ).denyAll()
                        .anyRequest().authenticated()
                )
                .headers(headers -> headers
                        .cacheControl(cacheControl -> cacheControl.disable())
                        .addHeaderWriter(new OAuthCacheControlHeadersWriter(
                                settings.getJwkSetEndpoint(),
                                oauthProperties.jwksCacheTtl()
                        ))
                )
                .securityContext(context -> context.securityContextRepository(securityContexts))
                .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(
                        new LoginUrlAuthenticationEntryPoint(authorizationProperties.loginUri().toString())
                ))
                .csrf(csrf -> csrf.ignoringRequestMatchers(authorizationServer.getEndpointsMatcher()))
                .addFilterBefore(
                        new OAuthTokenEndpointTransactionFilter(transactionManager),
                        SecurityContextHolderFilter.class
                );
        return http.build();
    }

    private static void requireExplicitScope(OAuth2ClientCredentialsAuthenticationProvider provider) {
        provider.setAuthenticationValidator(new OAuth2ClientCredentialsAuthenticationValidator().andThen(context -> {
            OAuth2ClientCredentialsAuthenticationToken grant = context.getAuthentication();
            if (grant.getScopes().isEmpty()) {
                throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_SCOPE);
            }
        }));
    }

    @Bean
    AuthorizationServerSettings authorizationServerSettings(OAuthAuthorizationProperties properties) {
        return AuthorizationServerSettings.builder()
                .issuer(properties.issuer().toString())
                .build();
    }

    @Bean
    PasswordEncoder oauthClientPasswordEncoder(
            SessionProperties sessions,
            OAuthAuthorizationProperties authorization,
            OAuthClientProperties clients
    ) {
        if (authorization.refreshTokenTtl().compareTo(sessions.absoluteTtl()) > 0) {
            throw new IllegalStateException(
                    "IAM_OAUTH_REFRESH_TOKEN_TTL cannot exceed IAM_ABSOLUTE_SESSION_TTL"
            );
        }
        if (authorization.audience().equals(clients.serviceAudience())) {
            throw new IllegalStateException(
                    "IAM_OAUTH_SERVICE_AUDIENCE must differ from IAM_OAUTH_AUDIENCE"
            );
        }
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    OAuth2TokenCustomizer<JwtEncodingContext> oauthTokenClaimsCustomizer(
            OAuthTokenLifecycleService tokenLifecycle,
            OAuthAuthorizationProperties properties,
            OAuthClientProperties clients
    ) {
        return new OAuthTokenClaimsCustomizer(tokenLifecycle, properties, clients);
    }

}
