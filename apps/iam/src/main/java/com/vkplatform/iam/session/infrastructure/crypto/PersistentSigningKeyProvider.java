package com.vkplatform.iam.session.infrastructure.crypto;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.vkplatform.iam.session.application.port.out.SigningKeyProtector;
import com.vkplatform.iam.session.application.service.SigningKeyLookupService;
import com.vkplatform.iam.session.domain.SigningKey;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.List;

@Component
@ConditionalOnProperty(name = "iam.oauth.enabled", havingValue = "true")
public class PersistentSigningKeyProvider implements SigningKeyProvider {
    private final SigningKeyLookupService keys;
    private final SigningKeyProtector protector;
    private volatile CachedSigningJwk cached;

    public PersistentSigningKeyProvider(SigningKeyLookupService keys, SigningKeyProtector protector) {
        this.keys = keys;
        this.protector = protector;
    }

    @Override
    public List<JWK> selectSigningKey(JWKSelector selector) {
        SigningKey active = keys.active()
                .orElseThrow(() -> new IllegalStateException("active signing key is missing"));
        return selector.select(new JWKSet(signingJwk(active)));
    }

    @Override
    public List<JWK> selectPublishedKeys(JWKSelector selector) {
        List<JWK> published = keys.published()
                .stream()
                .<JWK>map(key -> publicJwk(key.id(), key.publicKeyX509()))
                .toList();
        if (published.isEmpty()) {
            throw new IllegalStateException("published signing keys are missing");
        }
        return selector.select(new JWKSet(published));
    }

    @Override
    public Readiness readiness() {
        try {
            SigningKey active = keys.active().orElse(null);
            if (active == null) {
                return new Readiness(false, "active_signing_key_missing");
            }
            signingJwk(active);
            return new Readiness(true, null);
        } catch (RuntimeException exception) {
            return new Readiness(false, "active_signing_key_unusable");
        }
    }

    private static RSAKey publicJwk(String id, byte[] encoded) {
        try {
            RSAPublicKey publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(encoded));
            return new RSAKey.Builder(publicKey)
                    .keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.RS256)
                    .keyID(id)
                    .build();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("persisted public key is invalid", exception);
        }
    }

    private RSAKey signingJwk(SigningKey active) {
        CachedSigningJwk current = cached;
        if (current != null && current.version() == active.version() && current.key().getKeyID().equals(active.id())) {
            return current.key();
        }
        RSAKey publicKey = publicJwk(active.id(), active.publicKeyX509());
        byte[] privateBytes = protector.decrypt(
                active.id(), active.protectionKeyVersion(), active.encryptedPrivateKey(), active.encryptionNonce()
        );
        try {
            RSAPrivateKey privateKey = (RSAPrivateKey) KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(privateBytes));
            if (!publicKey.getModulus().decodeToBigInteger().equals(privateKey.getModulus())) {
                throw new IllegalStateException("persisted signing key pair is inconsistent");
            }
            RSAKey result = new RSAKey.Builder(publicKey).privateKey(privateKey).build();
            cached = new CachedSigningJwk(active.version(), result);
            return result;
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("persisted signing key is invalid", exception);
        } finally {
            Arrays.fill(privateBytes, (byte) 0);
        }
    }

    private record CachedSigningJwk(long version, RSAKey key) {
    }
}
