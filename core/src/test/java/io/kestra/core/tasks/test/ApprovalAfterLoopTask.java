package io.kestra.core.tasks.test;

import java.time.Duration;
import java.util.List;

import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Task;
import io.kestra.plugin.core.debug.Return;
import io.kestra.plugin.core.flow.Approval;
import io.kestra.plugin.core.flow.LoopUntil;

import lombok.*;
import lombok.experimental.SuperBuilder;

@SuperBuilder
@ToString
@EqualsAndHashCode(callSuper = true)
@Getter
@NoArgsConstructor
@Plugin
public class ApprovalAfterLoopTask extends Approval {
    @Override
    protected List<Task> beforeDecision() {
        return List.of(
            LoopUntil.builder()
                .id(this.getId() + "_loop")
                .type(LoopUntil.class.getName())
                .tasks(List.of(Return.builder().id(this.getId() + "_attempt").type(Return.class.getName()).format(Property.ofExpression("{{ outputs." + this.getId() + "_loop.iterationCount ?? 1 }}")).build()))
                .condition(Property.ofExpression("{{ (outputs." + this.getId() + "_attempt.value | number) >= 3 }}"))
                .checkFrequency(LoopUntil.CheckFrequency.builder().interval(Property.ofValue(Duration.ofSeconds(1))).maxDuration(Property.ofValue(Duration.ofMinutes(1))).build())
                .failOnMaxReached(Property.ofValue(true))
                .build()
        );
    }
}
