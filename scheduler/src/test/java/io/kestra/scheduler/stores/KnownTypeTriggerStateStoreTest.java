package io.kestra.scheduler.stores;

import org.junit.jupiter.api.Test;

import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.models.triggers.TriggerId;
import io.kestra.core.scheduler.model.TriggerState;
import io.kestra.core.scheduler.model.TriggerType;
import io.kestra.scheduler.utils.InMemoryTriggerStateStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KnownTypeTriggerStateStoreTest {

    private static final TriggerId TRIGGER_ID = TriggerId.of("tenant", "io.kestra.tests", "flow", "trigger");

    @Test
    void shouldRefuseToOverwriteStateWhenTypeIsUnknown() {
        InMemoryTriggerStateStore delegate = new InMemoryTriggerStateStore();
        delegate.save(TriggerState.of(TRIGGER_ID, TriggerType.UNSCHEDULED, null, 0));
        KnownTypeTriggerStateStore store = new KnownTypeTriggerStateStore(delegate);

        assertThatThrownBy(() -> store.save(TriggerState.of(TRIGGER_ID, TriggerType.UNKNOWN, null, 0)))
            .isInstanceOf(KestraRuntimeException.class);
        assertThat(delegate.findByIdWithoutAcl(TRIGGER_ID)).get().extracting(TriggerState::getType).isEqualTo(TriggerType.UNSCHEDULED);
    }
}
