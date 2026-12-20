package com.vkplatform.iam.session.application.service;

import com.vkplatform.iam.session.api.command.OperatorContext;
import com.vkplatform.iam.session.application.port.out.IamSecurityTelemetry;
import com.vkplatform.iam.session.application.port.out.OperatorOperationRepository.CompletedOperation;
import com.vkplatform.iam.session.application.port.out.OperatorOperationRepository;
import com.vkplatform.iam.session.application.port.out.SigningKeyEventRepository;
import com.vkplatform.iam.session.application.port.out.SigningKeyFactory;
import com.vkplatform.iam.session.application.port.out.SigningKeyOperationGuardRepository;
import com.vkplatform.iam.session.application.port.out.SigningKeyProtector;
import com.vkplatform.iam.session.application.port.out.SigningKeyRepository;
import com.vkplatform.iam.session.application.port.out.SigningKeyRepository.KeyMetadata;
import com.vkplatform.iam.session.domain.SigningKey;
import com.vkplatform.iam.session.domain.SigningKeyStatus;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class SigningKeyLifecycleServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-29T04:00:00Z");
    private final SigningKeyOperationGuardRepository guard = mock(SigningKeyOperationGuardRepository.class);
    private final SigningKeyRepository keys = mock(SigningKeyRepository.class);
    private final OperatorOperationRepository completedOperations = mock(OperatorOperationRepository.class);
    private final SigningKeyFactory factory = mock(SigningKeyFactory.class);
    private final IamSecurityTelemetry telemetry = mock(IamSecurityTelemetry.class);
    private final SigningKeyLifecycleService service = new SigningKeyLifecycleService(
            guard, keys, mock(SigningKeyEventRepository.class), completedOperations, mock(SigningKeyProtector.class),
            factory, Duration.ofMinutes(6), telemetry, Clock.fixed(NOW, ZoneOffset.UTC)
    );

    @Test
    void skipsEmptyScheduledPollsButRecordsExplicitZeroResultsUnderTheGuard() {
        assertThat(service.pollExpired(new OperatorContext("scheduler", "poll"))).isZero();
        assertThat(service.retireExpired(new OperatorContext("operator", "manual"))).isZero();

        var order = inOrder(guard, completedOperations, keys);
        order.verify(guard).lock((short) 1);
        order.verify(completedOperations).find("poll");
        order.verify(keys).lockExpired(SigningKeyStatus.RETIRING, NOW);
        order.verify(guard).lock((short) 1);
        order.verify(completedOperations).find("manual");
        order.verify(keys).lockExpired(SigningKeyStatus.RETIRING, NOW);
        order.verify(completedOperations).record(new CompletedOperation(
                "manual", "retire-signing-keys", "operator", null, null, 0, NOW
        ));
        verifyNoMoreInteractions(completedOperations);
    }

    @Test
    void neverRepeatsRotationWhenTheRecordedKeyIsMissing() {
        when(completedOperations.find("op")).thenReturn(Optional.of(new CompletedOperation(
                "op", "rotate-signing-key", "operator", null, "missing", null, NOW
        )));
        assertThatThrownBy(() -> service.rotate(new OperatorContext("operator", "op")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("result key is missing");
        verify(keys).findMetadataById("missing");
        verifyNoMoreInteractions(keys);
    }

    @Test
    void rejectsChangedActorOrTargetBeforeLoadingKeys() {
        when(completedOperations.find("op")).thenReturn(Optional.of(new CompletedOperation(
                "op", "compromise-signing-key", "operator", "k1", null, null, NOW
        )));
        assertThatThrownBy(() -> service.compromise("k2", new OperatorContext("operator", "op")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.compromise("k1", new OperatorContext("another", "op")))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(keys);
    }

    @Test
    void recordsRotationAfterCommitAndItsReplayAsANoop() {
        when(telemetry.start()).thenReturn(7L);
        when(keys.lockByStatus(SigningKeyStatus.ACTIVE)).thenReturn(Optional.of(key("old")));
        when(factory.generate(NOW)).thenReturn(key("new"));
        OperatorContext context = new OperatorContext("operator", "op");

        service.rotate(context);

        verify(telemetry).recordAfterCommit(
                IamSecurityTelemetry.Operation.SIGNING_KEY_ROTATION, IamSecurityTelemetry.Outcome.SUCCESS, 7L
        );
        when(completedOperations.find("op")).thenReturn(Optional.of(new CompletedOperation(
                "op", "rotate-signing-key", "operator", null, "new", null, NOW
        )));
        when(keys.findMetadataById("new")).thenReturn(Optional.of(new KeyMetadata(
                "new", "RS256", SigningKeyStatus.ACTIVE, NOW, null, null, null
        )));

        service.rotate(context);

        verify(telemetry).record(
                IamSecurityTelemetry.Operation.SIGNING_KEY_ROTATION, IamSecurityTelemetry.Outcome.NOOP, 7L
        );
    }

    private static SigningKey key(String id) {
        return new SigningKey(id, new byte[]{1}, new byte[]{2}, new byte[12], "v1", NOW);
    }
}
