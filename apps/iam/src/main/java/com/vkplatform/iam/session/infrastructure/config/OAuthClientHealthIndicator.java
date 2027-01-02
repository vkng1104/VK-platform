package com.vkplatform.iam.session.infrastructure.config;

import com.vkplatform.iam.session.api.OAuthClientReadiness;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

@Component("oauthClientHealthIndicator")
@ConditionalOnProperty(name = "iam.oauth.enabled", havingValue = "true")
public final class OAuthClientHealthIndicator implements HealthIndicator {
    private final OAuthClientReadiness clients;

    public OAuthClientHealthIndicator(OAuthClientReadiness clients) {
        this.clients = clients;
    }

    @Override
    public Health health() {
        OAuthClientReadiness.Readiness readiness = clients.readiness();
        if (!readiness.ready()) {
            String action = switch (readiness.reason()) {
                case "oauth_client_secret_expired" -> "rotate_oauth_client_secret";
                case "oauth_client_state_unavailable" -> "check_oauth_client_persistence";
                case "oauth_client_secret_missing" -> "reconcile_with_bootstrap_credentials";
                default -> "run_explicit_oauth_client_reconciliation";
            };
            Health.Builder health = Health.down()
                    .withDetail("reason", readiness.reason())
                    .withDetail("action", action);
            if (readiness.clientId() != null) {
                health.withDetail("client_id", readiness.clientId());
            }
            return health.build();
        }
        return Health.up().build();
    }
}
