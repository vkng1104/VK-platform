package com.vkplatform.iam.session.domain;

import java.time.Instant;
import java.util.Objects;

public final class SigningKey {
    private final String id;
    private final String algorithm;
    private final byte[] publicKeyX509;
    private byte[] encryptedPrivateKey;
    private byte[] encryptionNonce;
    private String protectionKeyVersion;
    private SigningKeyStatus status;
    private final Instant activatedAt;
    private Instant publishUntil;
    private Instant retiredAt;
    private Instant compromisedAt;
    private long version;

    public static SigningKey restore(
            String id, byte[] publicKey, byte[] ciphertext, byte[] nonce, String protectionVersion,
            Instant activatedAt, SigningKeyStatus status, Instant publishUntil, Instant retiredAt,
            Instant compromisedAt, long version
    ) {
        SigningKey key = new SigningKey(id, publicKey, ciphertext, nonce, protectionVersion, activatedAt);
        key.status = status;
        key.publishUntil = publishUntil;
        key.retiredAt = retiredAt;
        key.compromisedAt = compromisedAt;
        key.version = version;
        return key;
    }

    public SigningKey(
            String id,
            byte[] publicKeyX509,
            byte[] encryptedPrivateKey,
            byte[] encryptionNonce,
            String protectionKeyVersion,
            Instant now
    ) {
        this.id = requireValidId(id);
        this.algorithm = "RS256";
        this.publicKeyX509 = copy(publicKeyX509, "public key");
        this.encryptedPrivateKey = copy(encryptedPrivateKey, "encrypted private key");
        this.encryptionNonce = copy(encryptionNonce, "encryption nonce");
        this.protectionKeyVersion = requireText(
                protectionKeyVersion,
                "protection-key version",
                64
        );
        this.status = SigningKeyStatus.ACTIVE;
        this.activatedAt = Objects.requireNonNull(now);
    }

    public static String requireValidId(String value) {
        if (value == null || !value.matches("[A-Za-z0-9._-]{1,128}")) {
            throw new IllegalArgumentException("signing-key ID is invalid");
        }
        return value;
    }

    public String id() {
        return id;
    }

    public String algorithm() {
        return algorithm;
    }

    public byte[] publicKeyX509() {
        return publicKeyX509.clone();
    }

    public byte[] encryptedPrivateKey() {
        return encryptedPrivateKey.clone();
    }

    public byte[] encryptionNonce() {
        return encryptionNonce.clone();
    }

    public String protectionKeyVersion() {
        return protectionKeyVersion;
    }

    public SigningKeyStatus status() {
        return status;
    }

    public Instant activatedAt() {
        return activatedAt;
    }

    public Instant publishUntil() {
        return publishUntil;
    }

    public Instant retiredAt() {
        return retiredAt;
    }

    public Instant compromisedAt() {
        return compromisedAt;
    }

    public long version() {
        return version;
    }

    public void beginRetirement(Instant now, Instant publicationDeadline) {
        Objects.requireNonNull(now);
        Objects.requireNonNull(publicationDeadline);
        if (status != SigningKeyStatus.ACTIVE
                || now.isBefore(activatedAt)
                || !publicationDeadline.isAfter(now)) {
            throw new IllegalStateException("signing key cannot begin retirement");
        }
        status = SigningKeyStatus.RETIRING;
        publishUntil = publicationDeadline;
    }

    public boolean retire(Instant now) {
        Objects.requireNonNull(now);
        if (status == SigningKeyStatus.RETIRED || status == SigningKeyStatus.COMPROMISED) {
            return false;
        }
        if (status != SigningKeyStatus.RETIRING || now.isBefore(publishUntil)) {
            throw new IllegalStateException("signing key cannot be retired yet");
        }
        status = SigningKeyStatus.RETIRED;
        retiredAt = now;
        return true;
    }

    public boolean compromise(Instant now) {
        Objects.requireNonNull(now);
        if (status == SigningKeyStatus.COMPROMISED || status == SigningKeyStatus.RETIRED) {
            return false;
        }
        if ((status != SigningKeyStatus.ACTIVE && status != SigningKeyStatus.RETIRING)
                || now.isBefore(activatedAt)) {
            throw new IllegalStateException("signing key cannot be marked compromised");
        }
        status = SigningKeyStatus.COMPROMISED;
        publishUntil = now;
        compromisedAt = now;
        return true;
    }

    public void replaceProtection(String version, byte[] ciphertext, byte[] nonce) {
        encryptedPrivateKey = copy(ciphertext, "encrypted private key");
        encryptionNonce = copy(nonce, "encryption nonce");
        protectionKeyVersion = requireText(version, "protection-key version", 64);
    }

    private static byte[] copy(byte[] value, String name) {
        if (value == null || value.length == 0) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value.clone();
    }

    private static String requireText(String value, String name, int maxLength) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new IllegalArgumentException(name + " is invalid");
        }
        return value.strip();
    }
}
