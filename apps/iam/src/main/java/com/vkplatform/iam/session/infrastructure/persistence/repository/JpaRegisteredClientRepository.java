package com.vkplatform.iam.session.infrastructure.persistence.repository;

import com.vkplatform.iam.session.application.port.out.OAuthClientRepository;
import com.vkplatform.iam.session.domain.OAuthClient;
import com.vkplatform.iam.session.infrastructure.persistence.entity.OAuthClientEntity;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.stereotype.Repository;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Repository
public class JpaRegisteredClientRepository implements RegisteredClientRepository, OAuthClientRepository {
    private final SpringDataOAuthClientRepository clients;
    private final OAuthJsonCodec json = new OAuthJsonCodec();

    JpaRegisteredClientRepository(SpringDataOAuthClientRepository clients) {
        this.clients = clients;
    }

    @Override
    public void save(RegisteredClient client) {
        Assert.notNull(client, "registeredClient cannot be null");
        register(new OAuthClient(new OAuthClient.Profile(
                client.getId(), client.getClientId(), client.getClientName(),
                client.getClientAuthenticationMethods().stream().map(ClientAuthenticationMethod::getValue)
                        .collect(Collectors.toSet()),
                client.getAuthorizationGrantTypes().stream().map(AuthorizationGrantType::getValue)
                        .collect(Collectors.toSet()),
                client.getRedirectUris(), client.getPostLogoutRedirectUris(), client.getScopes(),
                client.getClientSettings().getSettings(), client.getTokenSettings().getSettings()
        ), client.getClientIdIssuedAt(), client.getClientSecret(), client.getClientSecretExpiresAt()));
    }

    @Override
    public RegisteredClient findById(String id) {
        Assert.hasText(id, "id cannot be empty");
        return clients.findByIdAndDisabledAtIsNull(id).map(this::toObject).orElse(null);
    }

    @Override
    public RegisteredClient findByClientId(String clientId) {
        Assert.hasText(clientId, "clientId cannot be empty");
        return clients.findByClientIdAndDisabledAtIsNull(clientId).map(this::toObject).orElse(null);
    }

    @Override
    public Optional<OAuthClient> findActive(String clientId) {
        return clients.findByClientIdAndDisabledAtIsNull(clientId).map(this::toDomain);
    }

    @Override
    public Optional<OAuthClient> lockActive(String clientId) {
        return clients.findLockedByClientIdAndDisabledAtIsNull(clientId).map(this::toDomain);
    }

    @Override
    public List<String> otherActiveIds(String prefix, String desiredId) {
        return clients.findFirst100ByIdStartingWithAndIdNotAndDisabledAtIsNullOrderById(prefix, desiredId)
                .stream().map(SpringDataOAuthClientRepository.ClientId::getId).toList();
    }

    @Override
    public void disable(String id, Instant disabledAt) {
        OAuthClientEntity row = clients.getReferenceById(id);
        row.disabledAt(disabledAt);
        row.clientSecret(null);
        row.clientSecretExpiresAt(null);
    }

    @Override
    public void changeSecret(String id, String encodedSecret, Instant expiresAt) {
        OAuthClientEntity row = clients.getReferenceById(id);
        row.clientSecret(encodedSecret);
        row.clientSecretExpiresAt(expiresAt);
    }

    @Override
    public void register(OAuthClient client) {
        OAuthClient.Profile profile = client.profile();
        OAuthClientEntity row = clients.findById(profile.id()).orElseGet(OAuthClientEntity::new);
        row.id(profile.id());
        row.clientId(profile.clientId());
        row.clientName(profile.name());
        row.clientIdIssuedAt(client.issuedAt());
        row.clientSecret(client.encodedSecret());
        row.clientSecretExpiresAt(client.expiresAt());
        row.clientAuthenticationMethods(valuesOfStrings(profile.methods()));
        row.authorizationGrantTypes(valuesOfStrings(profile.grants()));
        row.redirectUris(valuesOfStrings(profile.redirects()));
        row.postLogoutRedirectUris(valuesOfStrings(profile.logoutRedirects()));
        row.scopes(valuesOfStrings(profile.scopes()));
        row.clientSettings(json.writeMap(profile.clientSettings()));
        row.tokenSettings(json.writeMap(profile.tokenSettings()));
        row.disabledAt(null);
        clients.save(row);
    }

    private OAuthClient toDomain(OAuthClientEntity row) {
        OAuthClient.Profile profile = new OAuthClient.Profile(
                row.getId(), row.clientId(), row.clientName(), values(row.clientAuthenticationMethods()),
                values(row.authorizationGrantTypes()), values(row.redirectUris()), values(row.postLogoutRedirectUris()),
                values(row.scopes()), json.readMap(row.clientSettings()), json.readMap(row.tokenSettings())
        );
        return new OAuthClient(profile, row.clientIdIssuedAt(), row.clientSecret(), row.clientSecretExpiresAt());
    }

    void flush() {
        clients.flush();
    }

    private RegisteredClient toObject(OAuthClientEntity entity) {
        RegisteredClient.Builder builder = RegisteredClient.withId(entity.getId())
                .clientId(entity.clientId())
                .clientIdIssuedAt(entity.clientIdIssuedAt())
                .clientSecret(entity.clientSecret())
                .clientSecretExpiresAt(entity.clientSecretExpiresAt())
                .clientName(entity.clientName())
                .clientAuthenticationMethods(methods -> values(entity.clientAuthenticationMethods())
                        .forEach(value -> methods.add(authenticationMethod(value))))
                .authorizationGrantTypes(types -> values(entity.authorizationGrantTypes())
                        .forEach(value -> types.add(grantType(value))))
                .redirectUris(uris -> uris.addAll(values(entity.redirectUris())))
                .postLogoutRedirectUris(uris -> uris.addAll(values(entity.postLogoutRedirectUris())))
                .scopes(scopes -> scopes.addAll(values(entity.scopes())));
        builder.clientSettings(ClientSettings.withSettings(json.readMap(entity.clientSettings())).build());
        builder.tokenSettings(TokenSettings.withSettings(json.readMap(entity.tokenSettings())).build());
        return builder.build();
    }

    private static Set<String> values(String value) {
        return value == null ? Set.of() : StringUtils.commaDelimitedListToSet(value);
    }

    private static String valuesOfStrings(Set<String> values) {
        return values.stream().sorted().collect(Collectors.joining(","));
    }

    private static ClientAuthenticationMethod authenticationMethod(String value) {
        if (ClientAuthenticationMethod.CLIENT_SECRET_BASIC.getValue().equals(value)) {
            return ClientAuthenticationMethod.CLIENT_SECRET_BASIC;
        }
        if (ClientAuthenticationMethod.CLIENT_SECRET_POST.getValue().equals(value)) {
            return ClientAuthenticationMethod.CLIENT_SECRET_POST;
        }
        if (ClientAuthenticationMethod.NONE.getValue().equals(value)) {
            return ClientAuthenticationMethod.NONE;
        }
        return new ClientAuthenticationMethod(value);
    }

    private static AuthorizationGrantType grantType(String value) {
        if (AuthorizationGrantType.AUTHORIZATION_CODE.getValue().equals(value)) {
            return AuthorizationGrantType.AUTHORIZATION_CODE;
        }
        if (AuthorizationGrantType.REFRESH_TOKEN.getValue().equals(value)) {
            return AuthorizationGrantType.REFRESH_TOKEN;
        }
        if (AuthorizationGrantType.CLIENT_CREDENTIALS.getValue().equals(value)) {
            return AuthorizationGrantType.CLIENT_CREDENTIALS;
        }
        return new AuthorizationGrantType(value);
    }
}
