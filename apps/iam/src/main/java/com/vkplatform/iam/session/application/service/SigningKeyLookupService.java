package com.vkplatform.iam.session.application.service;

import com.vkplatform.iam.session.application.port.out.SigningKeyRepository;
import com.vkplatform.iam.session.application.port.out.SigningKeyRepository.PublishedKey;
import com.vkplatform.iam.session.domain.SigningKey;
import com.vkplatform.iam.session.domain.SigningKeyStatus;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Transactional(readOnly = true)
public class SigningKeyLookupService {
    private final SigningKeyRepository keys;
    private final Clock clock;

    public SigningKeyLookupService(SigningKeyRepository keys, Clock clock) {
        this.keys = Objects.requireNonNull(keys);
        this.clock = Objects.requireNonNull(clock);
    }

    public Optional<SigningKey> active() {
        return keys.findByStatus(SigningKeyStatus.ACTIVE);
    }

    public List<PublishedKey> published() {
        // Both statuses must come from the same PostgreSQL snapshot during rotation.
        return keys.published(SigningKeyStatus.ACTIVE, SigningKeyStatus.RETIRING, clock.instant());
    }
}
