package com.vkplatform.iam.session.application.port.out;

public interface OAuthClientOperationGuardRepository {
    void lock(short id);
}
