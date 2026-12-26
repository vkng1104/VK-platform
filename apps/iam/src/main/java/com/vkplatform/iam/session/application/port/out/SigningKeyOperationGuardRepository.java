package com.vkplatform.iam.session.application.port.out;

public interface SigningKeyOperationGuardRepository {
    void lock(short id);
}
