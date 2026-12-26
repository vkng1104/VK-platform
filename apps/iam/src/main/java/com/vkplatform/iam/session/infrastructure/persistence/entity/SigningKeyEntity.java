package com.vkplatform.iam.session.infrastructure.persistence.entity;

import com.vkplatform.iam.platform.persistence.AbstractAssignedIdEntity;
import com.vkplatform.iam.session.domain.SigningKey;
import com.vkplatform.iam.session.domain.SigningKeyStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;

@Entity
@Table(name = "signing_keys", schema = "iam_session")
public class SigningKeyEntity extends AbstractAssignedIdEntity<String> {
    @Id
    @Column(length = 128)
    private String id;

    @Column(nullable = false, length = 16)
    private String algorithm;

    @Column(name = "public_key_x509", nullable = false)
    private byte[] publicKeyX509;

    @Column(name = "encrypted_private_key", nullable = false)
    private byte[] encryptedPrivateKey;

    @Column(name = "encryption_nonce", nullable = false)
    private byte[] encryptionNonce;

    @Column(name = "protection_key_version", nullable = false, length = 64)
    private String protectionKeyVersion;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private SigningKeyStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "activated_at", nullable = false)
    private Instant activatedAt;

    @Column(name = "publish_until")
    private Instant publishUntil;

    @Column(name = "retired_at")
    private Instant retiredAt;

    @Column(name = "compromised_at")
    private Instant compromisedAt;

    @Version
    @Column(nullable = false)
    private long version;

    protected SigningKeyEntity() {
    }

    public SigningKeyEntity(SigningKey key) {
        id = key.id();
        algorithm = key.algorithm();
        publicKeyX509 = key.publicKeyX509();
        createdAt = key.activatedAt();
        activatedAt = key.activatedAt();
        apply(key);
    }

    @Override
    public String getId() {
        return id;
    }

    public void apply(SigningKey key) {
        status = key.status();
        publishUntil = key.publishUntil();
        retiredAt = key.retiredAt();
        compromisedAt = key.compromisedAt();
        encryptedPrivateKey = key.encryptedPrivateKey();
        encryptionNonce = key.encryptionNonce();
        protectionKeyVersion = key.protectionKeyVersion();
    }

    public SigningKey toDomain() {
        return SigningKey.restore(
                id, publicKeyX509, encryptedPrivateKey, encryptionNonce, protectionKeyVersion,
                activatedAt, status, publishUntil, retiredAt, compromisedAt, version
        );
    }
}
