package io.kestra.core.models.flows;

import java.io.File;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.flows.input.FormInput;
import io.kestra.core.models.flows.input.StringInput;
import io.kestra.core.models.validations.ModelValidator;
import io.kestra.core.serializers.YamlParser;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.core.log.Log;

import jakarta.inject.Inject;
import jakarta.validation.ConstraintViolationException;

import static org.assertj.core.api.Assertions.assertThat;

@KestraTest
class FlowTest {

    @Inject
    ModelValidator modelValidator;

    @Test
    void duplicate() {
        Flow flow = this.parse("flows/invalids/duplicate.yaml");
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getConstraintViolations().size()).isEqualTo(1);

        assertThat(validate.get().getMessage()).contains("Duplicate task id with name [date]");
        assertThat(validate.get().getMessage()).contains("Duplicate trigger id with name [trigger]");
    }

    @Test
    void duplicateInputs() {
        Flow flow = this.parse("flows/invalids/duplicate-inputs.yaml");
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getConstraintViolations().size()).isEqualTo(1);

        assertThat(validate.get().getMessage()).contains("Duplicate input with name [first_input]");
    }

    @Test
    void duplicateParallel() {
        Flow flow = this.parse("flows/invalids/duplicate-parallel.yaml");
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getConstraintViolations().size()).isEqualTo(1);

        assertThat(validate.get().getMessage()).contains("Duplicate task id with name [t3]");
    }

    @Test
    void duplicateUpdate() {
        Flow flow = this.parse("flows/valids/logs.yaml");
        Flow updated = this.parse("flows/invalids/duplicate.yaml");
        Optional<ConstraintViolationException> validate = flow.validateUpdate(updated);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getConstraintViolations().size()).isEqualTo(1);

        assertThat(validate.get().getMessage()).contains("Illegal flow id update");
    }

    @Test
    void switchTaskInvalid() {
        Flow flow = this.parse("flows/invalids/switch-invalid.yaml");
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getConstraintViolations().size()).isEqualTo(1);

        assertThat(validate.get().getMessage()).contains("tasks[impossible]: No task defined, neither cases or default have any tasks");
    }

    @Test
    void workingDirectoryNoTasks() {
        Flow flow = this.parse("flows/invalids/workingdirectory-no-tasks.yaml");
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getConstraintViolations().size()).isEqualTo(2);

        assertThat(validate.get().getMessage()).contains("tasks[impossible]: The 'tasks' property cannot be empty");
    }

    @Test
    void shouldRejectATaskIdOfAWorkingDirectoryInternalTask() {
        Flow flow = this.parse("flows/invalids/workingdirectory-reserved-task-id.yaml");
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("Duplicate task id with name [build_close]");
    }

    @Test
    void allTasksWithChildsAndTriggerIds() {
        Flow flow = this.parse("flows/valids/trigger-flow-listener-no-inputs.yaml");
        List<String> all = flow.allTasksWithChildsAndTriggerIds();

        assertThat(all.size()).isEqualTo(3);
    }

    @Test
    void inputValidation() {
        Flow flow = this.parse("flows/invalids/inputs-validation.yaml");
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getConstraintViolations().size()).isEqualTo(17);

        assertThat(validate.get().getMessage()).contains("inputs[file]: inputs of type 'FILE' only support `defaults` as local files using a file URI");
        assertThat(validate.get().getMessage()).contains("inputs[array1]: `itemType` cannot be ARRAY");
        assertThat(validate.get().getMessage()).contains("inputs[array2]: `itemType` cannot be SECRET");
        assertThat(validate.get().getMessage()).contains("inputs[array3]: `itemType` cannot be MULTISELECT");
        assertThat(validate.get().getMessage()).contains("inputs[array4]: `itemType` cannot be SELECT");
        assertThat(validate.get().getMessage()).contains("inputs[multiselect1]: `itemType` cannot be ARRAY");
        assertThat(validate.get().getMessage()).contains("inputs[multiselect2]: `itemType` cannot be SECRET");
        assertThat(validate.get().getMessage()).contains("inputs[multiselect3]: `itemType` cannot be MULTISELECT");
        assertThat(validate.get().getMessage()).contains("inputs[multiselect4]: `itemType` cannot be SELECT");
        assertThat(validate.get().getMessage()).contains("inputs[array5]: `itemType` cannot be TABLE");
        assertThat(validate.get().getMessage()).contains("inputs[table4]: field `attachment` cannot be of type FILE");
        assertThat(validate.get().getMessage()).contains("inputs[table1]: `columns` declares the id `size` more than once");
        assertThat(validate.get().getMessage()).contains("inputs[table2]: field `region` cannot declare `dependsOn`");
        assertThat(validate.get().getMessage()).contains("inputs[table3]: `minRows` cannot be greater than `maxRows`");
        assertThat(validate.get().getMessage()).contains("inputs[table3]: filter on `region` is not about a declared column");
        assertThat(validate.get().getMessage()).contains("inputs[table3]: filter on `size` has an empty list to compare the cells to");
        assertThat(validate.get().getMessage()).contains("Input 'table1' of type TABLE is only available in Enterprise Edition.");
    }

    // This test is done to ensure the equals is checking the right fields and also make sure the Maps orders don't negate the equality even if they are not the same.
    // This can happen for eg. in the persistence layer that don't necessarily track LinkedHashMaps original property orders.
    @Test
    void equals() {
        Flow flowA = baseFlow();
        LinkedHashMap<String, Object> triggerInputsReverseOrder = new LinkedHashMap<>();
        triggerInputsReverseOrder.put("c", "d");
        triggerInputsReverseOrder.put("a", "b");
        Flow flowABis = baseFlow().toBuilder().revision(2).triggers(List.of(io.kestra.plugin.core.trigger.Flow.builder().inputs(triggerInputsReverseOrder).build())).build();
        assertThat(flowA.equalsWithoutRevision(flowABis)).isTrue();

        Flow flowB = baseFlow().toBuilder().id("b").build();
        assertThat(flowA.equalsWithoutRevision(flowB)).isFalse();

        Flow flowAnotherTenant = baseFlow().toBuilder().tenantId("b").build();
        assertThat(flowA.equalsWithoutRevision(flowAnotherTenant)).isFalse();
    }

    private static Flow baseFlow() {
        LinkedHashMap<String, Object> triggerInputs = new LinkedHashMap<>();
        triggerInputs.put("a", "b");
        triggerInputs.put("c", "d");
        return Flow.builder()
            .id("a")
            .namespace("a")
            .revision(1)
            .tenantId("a")
            .inputs(List.of(StringInput.builder().id("a").build(), StringInput.builder().id("b").build()))
            .tasks(List.of(Log.builder().message("a").build(), Log.builder().message("b").build()))
            .triggers(List.of(io.kestra.plugin.core.trigger.Flow.builder().inputs(triggerInputs).build()))
            .build();
    }

    private Flow parse(String path) {
        URL resource = TestsUtils.class.getClassLoader().getResource(path);
        assert resource != null;

        File file = new File(resource.getFile());

        return YamlParser.parse(file, Flow.class);
    }

    @Test
    void resolvableInputsExpandsFormsToDottedLeaves() {
        // A flow whose FORM 'environment' groups 'region', plus an ungrouped top-level input.
        Flow flow = Flow.builder()
            .id("a")
            .namespace("a")
            .inputs(
                List.of(
                    FormInput.builder()
                        .id("environment")
                        .type(Type.FORM)
                        .inputs(List.of(StringInput.builder().id("region").type(Type.STRING).build()))
                        .build(),
                    StringInput.builder().id("api_key").type(Type.STRING).build()
                )
            )
            .build();

        // resolvableInputs() must flatten the FORM into a dotted leaf and leave the ungrouped input untouched;
        // no FORM node survives, and the leaf keeps its concrete subtype (downstream casts depend on it).
        List<Input<?>> resolved = flow.resolvableInputs();

        assertThat(resolved).hasSize(2);
        assertThat(resolved).noneMatch(input -> input instanceof FormInput);
        assertThat(resolved.getFirst()).isInstanceOf(StringInput.class);
        assertThat(resolved.stream().map(Input::getId)).containsExactly("environment.region", "api_key");
    }

    @Test
    void resolvableInputsEmptyWhenNoInputs() {
        // The accessor must never return null even when the flow declares no inputs, so every caller can stream it.
        Flow flow = Flow.builder().id("a").namespace("a").build();
        assertThat(flow.resolvableInputs()).isEmpty();
    }

    @Test
    void invalidNamespace() {
        Flow flow = Flow.builder().id("my-flow").namespace("My Team")
        .tasks(List.of(Log.builder().id("log").type(Log.class.getName()).message("hello").build())).build();

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage())
         .contains("namespace: use lowercase letters, digits, \"-\" and \"_\", with \".\" between parts.");
    }

    @Test
    void illegalNamespaceUpdate() {
        Flow original = Flow.builder()
            .id("my-flow")
            .namespace("io.kestra.prod")
            .tasks(List.of(Log.builder().id("log").type(Log.class.getName()).message("hello").build()))
            .build();

        Flow updated = original.toBuilder()
            .namespace("io.kestra.dev")
            .build();

        Optional<ConstraintViolationException> validate = original.validateUpdate(updated);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getMessage()).contains("Illegal namespace update");
    }
}