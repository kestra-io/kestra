package io.kestra.core.tasks.test;

import java.util.List;

import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.utils.ListUtils;
import io.kestra.plugin.core.debug.Return;

import lombok.*;
import lombok.experimental.SuperBuilder;

@SuperBuilder
@ToString
@EqualsAndHashCode(callSuper = true)
@Getter
@NoArgsConstructor
@Plugin
public class ApprovalWithFinallyTask extends ApprovalAfterTask {
    @Override
    protected List<Task> finallyTasks() {
        return ListUtils.concat(
            List.of(Return.builder().id(this.getId() + "_settled").type(Return.class.getName()).format(Property.ofValue("settled")).build()),
            super.finallyTasks()
        );
    }
}
