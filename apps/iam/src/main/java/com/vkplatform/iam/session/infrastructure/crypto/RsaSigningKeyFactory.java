package com.vkplatform.iam.session.infrastructure.crypto;

import com.vkplatform.iam.session.application.port.out.SigningKeyFactory;
import com.vkplatform.iam.session.application.port.out.SigningKeyProtector;
import com.vkplatform.iam.session.domain.SigningKey;
import com.vkplatform.iam.session.infrastructure.config.OAuthProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "iam.oauth.enabled", havingValue = "true")
public final class RsaSigningKeyFactory implements SigningKeyFactory {
    private final OAuthProperties bootstrapProperties;
    private final SigningKeyProtector protector;

    public RsaSigningKeyFactory(OAuthProperties bootstrapProperties, SigningKeyProtector protector) {
        this.bootstrapProperties = bootstrapProperties;
        this.protector = protector;
    }

    @Override
    public SigningKey bootstrap(Instant now) {
        return create(requireBootstrapKeyId(), loadBootstrapPair(), now);
    }

    @Override
    public SigningKey generate(Instant now) {
        return create(generatedKeyId(), generateKeyPair(), now);
    }

    private SigningKey create(String keyId, KeyPair pair, Instant now) {
        byte[] privateBytes = pair.getPrivate().getEncoded();
        try {
            SigningKeyProtector.EncryptedPrivateKey encrypted = protector.encrypt(
                    keyId,
                    privateBytes
            );
            return new SigningKey(
                    keyId,
                    pair.getPublic().getEncoded(),
                    encrypted.ciphertext(),
                    encrypted.nonce(),
                    encrypted.protectionKeyVersion(),
                    now
            );
        } finally {
            Arrays.fill(privateBytes, (byte) 0);
        }
    }

    private KeyPair loadBootstrapPair() {
        requireConfigured(
                bootstrapProperties.signingPrivateKeyPkcs8Base64(),
                "IAM_OAUTH_SIGNING_PRIVATE_KEY_PKCS8_BASE64"
        );
        requireConfigured(
                bootstrapProperties.signingPublicKeyX509Base64(),
                "IAM_OAUTH_SIGNING_PUBLIC_KEY_X509_BASE64"
        );
        return RsaKeyLoader.load(
                bootstrapProperties.signingPrivateKeyPkcs8Base64(),
                bootstrapProperties.signingPublicKeyX509Base64()
        );
    }

    private String requireBootstrapKeyId() {
        requireConfigured(bootstrapProperties.signingKeyId(), "IAM_OAUTH_SIGNING_KEY_ID");
        return requireKeyId(bootstrapProperties.signingKeyId());
    }

    private static KeyPair generateKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(3072);
            return generator.generateKeyPair();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("RSA signing key cannot be generated", exception);
        }
    }

    private static String generatedKeyId() {
        return "rsa-" + UUID.randomUUID();
    }

    private static String requireKeyId(String value) {
        if (value == null || !value.matches("[A-Za-z0-9._-]{1,128}")) {
            throw new IllegalArgumentException("signing-key ID is invalid");
        }
        return value;
    }

    private static void requireConfigured(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required for explicit signing-key bootstrap");
        }
    }
}
