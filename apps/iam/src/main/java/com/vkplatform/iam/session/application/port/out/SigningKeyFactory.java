package com.vkplatform.iam.session.application.port.out;

import com.vkplatform.iam.session.domain.SigningKey;

import java.time.Instant;

public interface SigningKeyFactory {
    SigningKey bootstrap(Instant now);

    SigningKey generate(Instant now);
}
