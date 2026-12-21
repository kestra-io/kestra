package io.kestra.core.validations;

import java.io.File;
import java.net.URL;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.assets.Asset;
import io.kestra.core.models.assets.AssetIdentifier;
import io.kestra.core.models.assets.AssetsDeclaration;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.OutputType;
import io.kestra.core.models.flows.FlowSource;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.validations.ModelValidator;
import io.kestra.core.models.validations.ValidateConstraintViolation;
import io.kestra.core.models.validations.ValidationError;
import io.kestra.core.serializers.YamlParser;
import io.kestra.core.services.FlowService;
import io.kestra.core.tenant.TenantService;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.core.flow.Sequential;
import io.kestra.plugin.core.log.Log;
import io.kestra.plugin.core.runner.Process;

import jakarta.inject.Inject;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@KestraTest
class FlowValidationTest {
    @Inject
    private ModelValidator modelValidator;

    @Inject
    private FlowService flowService;

    private static final ObjectMapper mapper = new ObjectMapper();

    // Helper class to create JsonProcessingException with location
    private static class TestJsonProcessingException extends JsonProcessingException {
        public TestJsonProcessingException(String msg, JsonLocation location) {
            super(msg, location);
        }

        public TestJsonProcessingException(String msg) {
            super(msg);
        }
    }

    @Test
    void testFormatYamlErrorMessage_WithExpectedFieldName() throws JsonProcessingException {
        JsonProcessingException e = new TestJsonProcessingException("Expected a field name", new JsonLocation(null, 100, 5, 10));
        Object dummyTarget = new Object(); // Dummy target for toConstraintViolationException

        ConstraintViolationException result = YamlParser.toConstraintViolationException(dummyTarget, "test resource", e);

        assertThat(result.getMessage()).contains("YAML syntax error: Invalid structure").contains("(at line 5)");
    }

    @Test
    void testFormatYamlErrorMessage_WithMappingStartEvent() throws JsonProcessingException {
        JsonProcessingException e = new TestJsonProcessingException("MappingStartEvent", new JsonLocation(null, 200, 3, 5));
        Object dummyTarget = new Object();

        ConstraintViolationException result = YamlParser.toConstraintViolationException(dummyTarget, "test resource", e);

        assertThat(result.getMessage()).contains("YAML syntax error: Unexpected mapping start").contains("(at line 3)");
    }

    @Test
    void testFormatYamlErrorMessage_WithScalarValue() throws JsonProcessingException {
        JsonProcessingException e = new TestJsonProcessingException("Scalar value", new JsonLocation(null, 150, 7, 12));
        Object dummyTarget = new Object();

        ConstraintViolationException result = YamlParser.toConstraintViolationException(dummyTarget, "test resource", e);

        assertThat(result.getMessage()).contains("YAML syntax error: Expected a simple value").contains("(at line 7)");
    }

    @Test
    void testFormatYamlErrorMessage_GenericError() throws JsonProcessingException {
        JsonProcessingException e = new TestJsonProcessingException("Some other error", new JsonLocation(null, 50, 2, 8));
        Object dummyTarget = new Object();

        ConstraintViolationException result = YamlParser.toConstraintViolationException(dummyTarget, "test resource", e);

        assertThat(result.getMessage()).contains("YAML parsing error: Some other error").contains("(at line 2)");
    }

    @Test
    void testFormatYamlErrorMessage_NoLocation() throws JsonProcessingException {
        JsonProcessingException e = new TestJsonProcessingException("Expected a field name");
        Object dummyTarget = new Object();

        ConstraintViolationException result = YamlParser.toConstraintViolationException(dummyTarget, "test resource", e);

        assertThat(result.getMessage()).contains("YAML syntax error: Invalid structure").doesNotContain("at line");
    }

    @Test
    void testValidateFlowWithYamlSyntaxError() {
        String invalidYaml = """
            id: test-flow
            namespace: io.kestra.unittest
            tasks:
              - id:hello
                type: io.kestra.plugin.core.log.Log
                message: {{ abc }}

            """;
        List<ValidateConstraintViolation> results = flowService.validate("my-tenant", List.of(new FlowSource(null, invalidYaml)));

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().getErrors()).singleElement()
            .extracting(ValidationError::detail).asString().contains("YAML parsing error").contains("at line");
    }

    @Test
    void testValidateFlowWithUndefinedVariable() {
        String yamlWithUndefinedVar = """
            id: test-flow
            namespace: io.kestra.unittest
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: {{ undefinedVar }}
            """;

        List<ValidateConstraintViolation> results = flowService.validate("my-tenant", List.of(new FlowSource(null, yamlWithUndefinedVar)));

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().getErrors()).isNotEmpty();
    }

    @Test
    void invalidRecursiveFlow() {
        Flow flow = this.parse("flows/invalids/recursive-flow.yaml");
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getMessage()).contains("Invalid Flow: Recursive call to flow [io.kestra.tests.recursive-flow]");
    }

    @Test
    void systemLabelShouldFailValidation() {
        Flow flow = this.parse("flows/invalids/system-labels.yaml");
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getMessage()).contains("System labels can only be set by Kestra itself, offending label: system.label=system_key");
        assertThat(validate.get().getMessage()).contains("System labels can only be set by Kestra itself, offending label: system.id=id");
        assertThat(validate.get().getMessage()).contains("System labels can only be set by Kestra itself, offending label: system=value");
    }

    @Test
    void inputUsageWithSubtractionSymbolFailValidation() {
        Flow flow = this.parse("flows/invalids/inputs-key-with-subtraction-symbol-validation.yaml");
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isEqualTo(true);
        assertThat(validate.get().getMessage())
            .contains("Invalid input reference: use inputs[key-name] instead of inputs.key-name — keys with dashes require bracket notation, offending tasks: [hello]");
    }

    @Test
    void outputUsageWithSubtractionSymbolFailValidation() {
        Flow flow = this.parse("flows/invalids/outputs-key-with-subtraction-symbol-validation.yaml");
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isEqualTo(true);
        assertThat(validate.get().getMessage())
            .contains("Invalid output reference: use outputs[key-name] instead of outputs.key-name — keys with dashes require bracket notation, offending tasks: [use_output]");
        assertThat(validate.get().getMessage())
            .contains("Invalid output reference: use outputs[key-name] instead of outputs.key-name — keys with dashes require bracket notation, offending outputs: [final]");
    }

    @Test
    void shouldMatchInputIdLiterallyWhenCheckingDashedReferences() {
        String flowTemplate = """
            id: regex-id
            namespace: io.kestra.tests
            inputs:
              - id: "a.b-c"
                type: STRING
                defaults: value
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: "{{ inputs.%s }}"
            """;

        Optional<ConstraintViolationException> unrelatedReference = modelValidator.isValid(YamlParser.parse(flowTemplate.formatted("aXb-c"), Flow.class));
        Optional<ConstraintViolationException> literalReference = modelValidator.isValid(YamlParser.parse(flowTemplate.formatted("a.b-c"), Flow.class));

        assertThat(unrelatedReference).isEmpty();
        assertThat(literalReference).hasValueSatisfying(e -> assertThat(e.getMessage()).contains("Invalid input reference"));
    }

    @Test
    void validFlowShouldSucceed() {
        Flow flow = this.parse("flows/valids/minimal.yaml");
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isFalse();
    }

    @Test
    void multiselectInputWithExpressionAndNoValues_succeeds() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: zones
                type: MULTISELECT
                expression: "{{ ['a', 'b'] }}"
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hello
            """, Flow.class);

        assertThat(modelValidator.isValid(flow)).isEmpty();
    }

    @Test
    void shouldRejectAFlowWithTheSameIdSearchableOnAnInputAndAnOutput() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: orderId
                type: STRING
                searchable: true
            outputs:
              - id: orderId
                type: STRING
                value: "{{ inputs.orderId }}"
                searchable: true
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hello
            """, Flow.class);

        assertThat(modelValidator.isValid(flow)).get()
            .satisfies(violation -> assertThat(violation.getMessage()).contains("cannot be searchable on both an input and an output"));
    }

    @Test
    void shouldAcceptTheSameIdOnAnInputAndAnOutputWhenOnlyOneIsSearchable() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: orderId
                type: STRING
                searchable: true
            outputs:
              - id: orderId
                type: STRING
                value: "{{ inputs.orderId }}"
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hello
            """, Flow.class);

        assertThat(modelValidator.isValid(flow)).isEmpty();
    }

    @Test
    void shouldGetConstraintErrorGivenInputWithBothDefaultsAndPrefill() {
        // Given
        GenericFlow flow = GenericFlow.fromYaml(TenantService.MAIN_TENANT, """
            id: test
            namespace: unittest
            inputs:
              - id: input
                type: STRING
                prefill: "suggestion"
                defaults: "defaults"
            tasks: []
            """);

        // When
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        // Then
        assertThat(validate.isPresent()).isEqualTo(true);
        assertThat(validate.get().getMessage()).contains("Inputs with a default value cannot also have a prefill.");
    }

    @Test
    void scheduledFlowInputDefaults_valid() {
        // Given
        Flow flow = this.parse("flows/valids/scheduled-inputs-defaults.yaml");

        // When
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        // Then
        assertThat(validate).isEmpty();
    }

    @Test
    void scheduledFlowMissingInputDefaults_failValidation() {
        // Given
        Flow flow = this.parse("flows/invalids/scheduled-missing-inputs-defaults.yaml");

        // When
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        // Then
        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("Missing inputs for Schedule Trigger 'every_minute', missing inputs: 'user2'");
    }

    @Test
    void scheduledFlowMissingInputDefaults2_failValidation() {
        // Given
        Flow flow = this.parse("flows/invalids/scheduled-missing-inputs-defaults-2.yaml");

        // When
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        // Then
        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("Missing inputs for Schedule Trigger 'every_minute', missing inputs: 'user2'");
    }

    @Test
    void scheduledFlowNotSupplyingConditionalInput_valid() {
        Flow flow = YamlParser.parse("""
            id: dependson_schedule
            namespace: company.team
            inputs:
              - id: initial_var
                type: BOOL
                defaults: false
              - id: conditional_var
                type: ARRAY
                itemType: STRING
                dependsOn:
                  inputs:
                    - initial_var
                  condition: "{{ inputs.initial_var == true }}"
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: "{{ inputs.initial_var }}"
            triggers:
              - id: every_hour
                type: io.kestra.plugin.core.trigger.Schedule
                cron: "0 * * * *"
                inputs:
                  initial_var: false
            """, Flow.class);

        assertThat(modelValidator.isValid(flow)).isEmpty();
    }

    @Test
    void webhookFlowMissingRequiredInput_failValidation() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: name
                type: STRING
                required: true
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            triggers:
              - id: hook
                type: io.kestra.plugin.core.trigger.Webhook
                key: mykey
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("Missing inputs for Webhook Trigger 'hook', missing inputs: 'name'");
    }

    @Test
    void webhookFlowSuppliesRequiredInput_valid() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: name
                type: STRING
                required: true
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            triggers:
              - id: hook
                type: io.kestra.plugin.core.trigger.Webhook
                key: mykey
                inputs:
                  name: "{{ trigger.body.name }}"
            """, Flow.class);

        assertThat(modelValidator.isValid(flow)).isEmpty();
    }

    @Test
    void webhookFlowMissingOptionalInput_valid() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: name
                type: STRING
                required: false
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            triggers:
              - id: hook
                type: io.kestra.plugin.core.trigger.Webhook
                key: mykey
            """, Flow.class);

        assertThat(modelValidator.isValid(flow)).isEmpty();
    }

    @Test
    void shouldGetConstraintErrorGivenOptionalInputWithDefault() {
        // Given
        GenericFlow flow = GenericFlow.fromYaml(TenantService.MAIN_TENANT, """
            id: test
            namespace: unittest
            inputs:
              - id: input
                type: STRING
                defaults: "defaults"
                required: false
            tasks: []
            """);

        // When
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        // Then
        assertThat(validate.isPresent()).isEqualTo(true);
        assertThat(validate.get().getMessage()).contains("Inputs with a default value must be required, since the default is always applied.");
    }

    @Test
    void inputDefaultOutsideSelectValues_failValidation() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: color
                type: SELECT
                values: [red, green, blue]
                defaults: purple
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("Invalid default for input 'color'");
        assertThat(validate.get().getMessage()).contains("it must match the values");
    }

    @Test
    void inputDefaultNotMatchingType_failValidation() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: count
                type: INT
                defaults: notanumber
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("Invalid default for input 'count'");
        assertThat(validate.get().getMessage()).contains("is not a valid INT value");
    }

    @Test
    void tableInputDefaultsNotMatchingColumns_failValidation() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: components
                type: TABLE
                maxRows: 3
                columns:
                  - id: name
                    type: STRING
                  - id: cpus
                    type: INT
                    min: 1
                  - id: os
                    type: SELECT
                    values: [linux, windows]
                    required: false
                defaults:
                  - name: web
                    cpus: 2
                    os: linux
                  - name: db
                    cpus: 0
                  - name: cache
                    cpus: many
                    os: macos
                  - cpus: 1
                    disk: 20
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage())
            .contains("Invalid default for input 'components'")
            .contains("it must have at most `3` rows")
            .contains("row 2, column `cpus`: it must be at least `1`, but received `0`")
            .contains("row 3, column `cpus`: `many` is not a valid INT value")
            .contains("row 3, column `os`: it must match the values")
            .contains("row 4, column `disk`: it is not declared")
            .contains("row 4, column `name`: missing required value")
            .doesNotContain("row 1")
            .doesNotContain("row 2, column `os`");
    }

    @Test
    void filteredTableDefaults_rowBoundsLeftToTheRowsAnExecutionGets() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: types
                type: MULTISELECT
                values: [linux, windows]
              - id: components
                type: TABLE
                maxRows: 2
                dependsOn:
                  inputs: [types]
                filters:
                  - column: type
                    operation: IN
                    value: "{{ inputs.types }}"
                columns:
                  - id: type
                    type: STRING
                  - id: cpus
                    type: INT
                    min: 1
                defaults:
                  - {type: linux, cpus: 2}
                  - {type: windows, cpus: 0}
                  - {type: linux, cpus: 4}
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage())
            .contains("row 2, column `cpus`: it must be at least `1`, but received `0`")
            .doesNotContain("rows");
    }

    @Test
    void tableColumnsWithPrefillAndExpression_valid() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: components
                type: TABLE
                columns:
                  - id: cpus
                    type: INT
                    prefill: 2
                  - id: type
                    type: SELECT
                    expression: "{{ ['linux', 'windows'] }}"
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.map(ConstraintViolationException::getMessage).orElse(""))
            .doesNotContain("cannot declare")
            .contains("Input 'components' of type TABLE is only available in Enterprise Edition.");
    }

    @Test
    void tableInputDefaultsWithExpressions_valid() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: components
                type: TABLE
                columns:
                  - id: cpus
                    type: INT
                defaults:
                  - cpus: "{{ 1 + 1 }}"
              - id: computed
                type: TABLE
                columns:
                  - id: cpus
                    type: INT
                defaults: "{{ kv('components') }}"
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.map(ConstraintViolationException::getMessage).orElse("")).doesNotContain("Invalid default");
    }

    @Test
    void inputDefaultAsExpression_valid() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: count
                type: INT
                defaults: "{{ 1 + 1 }}"
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        assertThat(modelValidator.isValid(flow)).isEmpty();
    }

    @Test
    void triggerInputNotMatchingType_failValidation() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: num
                type: INT
                required: true
            triggers:
              - id: every_minute
                type: io.kestra.plugin.core.trigger.Schedule
                cron: "* * * * *"
                inputs:
                  num: abc
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: "n={{ inputs.num }}"
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("Invalid value for input 'num' supplied by Schedule Trigger 'every_minute'");
        assertThat(validate.get().getMessage()).contains("is not a valid INT value");
    }

    @Test
    void outputLiteralNotMatchingType_failValidation() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            outputs:
              - id: answer
                type: INT
                value: abc
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("Invalid value for output 'answer'");
        assertThat(validate.get().getMessage()).contains("is not a valid INT value");
    }

    @Test
    void outputLiteralMatchingType_valid() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            outputs:
              - id: answer
                type: INT
                value: 123
            """, Flow.class);

        assertThat(modelValidator.isValid(flow)).isEmpty();
    }

    @Test
    void outputExpressionNotMatchingType_valid() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            outputs:
              - id: answer
                type: INT
                value: "{{ outputs.hello.value }}"
            """, Flow.class);

        assertThat(modelValidator.isValid(flow)).isEmpty();
    }

    @Test
    void webhookBlankKey_failValidation() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            triggers:
              - id: hook
                type: io.kestra.plugin.core.trigger.Webhook
                key: "   "
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("must not be blank");
    }

    @Test
    void shouldRejectAnAssetOutputInTheOpenSourceEdition() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            outputs:
              - id: vm
                type: ASSET
                value: web-01
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.map(ConstraintViolationException::getMessage).orElse(""))
            .contains("Output 'vm' of type ASSET is only available in Enterprise Edition.");
    }

    @Test
    void eeAllowsDefiningAssets() {
        Flow flow = Flow.builder()
            .id(TestsUtils.randomString())
            .namespace(TestsUtils.randomNamespace())
            .tasks(
                List.of(
                    Log.builder()
                        .id("log")
                        .type(Log.class.getName())
                        .message("any")
                        .assets(
                            new AssetsDeclaration(true, List.of(new AssetIdentifier(null, null, "anyId", "custom")), null)
                        )
                        .build()
                )
            )
            .build();

        Optional<ConstraintViolationException> violations = modelValidator.isValid(flow);

        assertThat(violations.isPresent()).isEqualTo(true);
        assertThat(violations.get().getConstraintViolations().stream().map(ConstraintViolation::getMessage)).satisfiesExactly(
            message -> assertThat(message).contains("Task 'log' can't have any `assets` because assets are only available in Enterprise Edition.")
        );
    };

    @Test
    void shouldRejectStaticallyInvalidAssetsOnTaskAndTrigger() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
                assets:
                  outputs:
                    - id: "bad id with spaces!"
                      type: TABLE
            triggers:
              - id: schedule
                type: io.kestra.plugin.core.trigger.Schedule
                cron: "0 0 1 1 *"
                assets:
                  outputs:
                    - id: "also bad"
                      type: TABLE
            """, Flow.class);

        assertThat(assetViolations(flow)).containsExactlyInAnyOrder(
            "Task 'hello' declares an invalid asset in `assets.outputs`: `id` must match \"%s\".".formatted(Asset.ID_PATTERN),
            "Trigger 'schedule' declares an invalid asset in `assets.outputs`: `id` must match \"%s\".".formatted(Asset.ID_PATTERN)
        );
    }

    @Test
    void shouldStillLoadATriggerThatSetsAssetFailureBehavior() throws Exception {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            triggers:
              - id: schedule
                type: io.kestra.plugin.core.trigger.Schedule
                cron: "0 0 1 1 *"
                assets:
                  assetFailureBehavior: FAIL
                  outputs:
                    - id: table
                      type: TABLE
            """, Flow.class);

        assertThat(modelValidator.isValid(flow)).isEmpty();
        assertThat(Property.asStaticList(flow.getTriggers().getFirst().getAssets().getOutputs(), Asset.class))
            .hasValueSatisfying(outputs -> assertThat(outputs).extracting(Asset::getId).containsExactly("table"));
    }

    @Test
    void shouldRejectMalformedAssetsDeclaration() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
                assets:
                  outputs:
                    - just-a-string
            """, Flow.class);

        assertThat(assetViolations(flow)).singleElement().asString()
            .startsWith("Task 'hello' declares a malformed `assets.outputs`:");
    }

    @Test
    void shouldAcceptTemplatedAssetsDeclaration() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            tasks:
              - id: items
                type: io.kestra.plugin.core.log.Log
                message: hi
                assets:
                  inputs:
                    - id: "{{ inputs.source }}"
                  outputs:
                    - id: "{{ inputs.target }}"
                      type: "{{ inputs.kind }}"
              - id: whole
                type: io.kestra.plugin.core.log.Log
                message: hi
                assets:
                  outputs: "{{ inputs.assets }}"
              - id: typed
                type: io.kestra.plugin.core.log.Log
                message: hi
                assets:
                  outputs:
                    - id: table
                      type: TABLE
                      metadata: "{{ inputs.metadata }}"
            """, Flow.class);

        assertThat(assetViolations(flow)).isEmpty();
    }

    private List<String> assetViolations(Flow flow) {
        return modelValidator.isValid(flow).stream()
            .flatMap(e -> e.getConstraintViolations().stream())
            .map(ConstraintViolation::getMessage)
            .flatMap(message -> Arrays.stream(message.split(", (?=(Task|Trigger) ')")))
            .filter(message -> message.contains("`assets."))
            .toList();
    }

    @Test
    void shouldNotFailValidationWhenSecretPropertyHasPlainTextValue() {
        // Given
        SecretFieldTask task = SecretFieldTask.builder()
            .id("secret-task")
            .type(SecretFieldTask.class.getName())
            .secretField("plain-text-value")
            .build();
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.tests")
            .tasks(List.of(task))
            .build();

        // When
        Optional<ConstraintViolationException> violation = modelValidator.isValid(flow);

        // Then: plain-text secret is a warning, not a hard validation error
        assertThat(violation).isEmpty();
    }

    @Test
    void shouldProduceWarningWhenSecretPropertyHasPlainTextValue() {
        // Given
        SecretFieldTask task = SecretFieldTask.builder()
            .id("secret-task")
            .type(SecretFieldTask.class.getName())
            .secretField("plain-text-value")
            .build();
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.tests")
            .tasks(List.of(task))
            .build();

        // When
        List<String> warnings = flowService.warnings(flow, TenantService.MAIN_TENANT);

        // Then
        assertThat(warnings).anyMatch(w -> w.contains("secret-task") && w.contains("secretField"));
    }

    @Test
    void formInputs_validNestedGrouping_succeeds() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: environment
                type: FORM
                inputs:
                  - id: region
                    type: STRING
                  - id: data_center
                    type: STRING
              - id: api_key
                type: SECRET
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        assertThat(modelValidator.isValid(flow)).isEmpty();
    }

    @Test
    void eeOnlyInputFailsValidationOnOpenSource() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: cfg
                type: REUSABLE_INPUTS
                ref: my_block
              - id: disks
                type: TABLE
                columns:
                  - id: size_gb
                    type: INT
              - id: env
                type: FORM
                inputs:
                  - id: volumes
                    type: TABLE
                    columns:
                      - id: size_gb
                        type: INT
              - id: vm
                type: ASSET
                assetType: io.kestra.plugin.ee.assets.VM
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getMessage())
            .contains("Input 'cfg' of type REUSABLE_INPUTS is only available in Enterprise Edition.")
            .contains("Input 'disks' of type TABLE is only available in Enterprise Edition.")
            .contains("Input 'volumes' of type TABLE is only available in Enterprise Edition.")
            .contains("Input 'vm' of type ASSET is only available in Enterprise Edition.");
    }

    @Test
    void shouldRejectAnAssetInputWhenItsAssetIdIsAnUnsafeOrInvalidRegex() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: unsafe
                type: ASSET
                assetId: "(a+)+$"
              - id: invalid
                type: ASSET
                assetId: "web-("
              - id: dynamic
                type: ASSET
                assetId: "{{ inputs.prefix }}"
              - id: valid
                type: ASSET
                assetId: "^web-"
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getMessage())
            .contains("inputs[unsafe]: `assetId` is too long or prone to catastrophic backtracking")
            .contains("inputs[invalid]: `assetId` is not a valid regular expression")
            .doesNotContain("inputs[dynamic]")
            .doesNotContain("inputs[valid]");
    }

    @Test
    void shouldRejectAssetWhenUsedAsAnArrayOrMultiselectItemType() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: array
                type: ARRAY
                itemType: ASSET
              - id: multiselect
                type: MULTISELECT
                itemType: ASSET
                values: [a]
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getMessage())
            .contains("inputs[array]: `itemType` cannot be ASSET")
            .contains("inputs[multiselect]: `itemType` cannot be ASSET");
    }

    @ParameterizedTest
    @ValueSource(strings = {"TABLE", "FORM", "REUSABLE_INPUTS", "SELECT", "MULTISELECT", "EMAIL"})
    void shouldLoadButRejectAFlowOutputWhenItsTypeIsInputOnly(String type) {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            outputs:
              - id: out
                type: %s
                value: hi
            """.formatted(type), Flow.class);

        assertThat(flow.getOutputs().getFirst().getType()).isEqualTo(OutputType.UNKNOWN);
        assertThat(modelValidator.isValid(flow)).hasValueSatisfying(violation -> assertThat(violation.getMessage())
            .contains("The output 'out' has an unknown type")
            .contains("STRING")
            .doesNotContain("is not a valid"));
    }

    @Test
    void formInputs_sameChildIdInDifferentForms_succeeds() {
        // Scoped uniqueness: a child id may repeat across different forms because the expanded paths differ.
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: environment
                type: FORM
                inputs:
                  - id: region
                    type: STRING
              - id: staging
                type: FORM
                inputs:
                  - id: region
                    type: STRING
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        assertThat(modelValidator.isValid(flow)).isEmpty();
    }

    @Test
    void formInputs_duplicateExpandedPath_failValidation() {
        // Two children with the same id inside one form expand to the same dotted path.
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: environment
                type: FORM
                inputs:
                  - id: region
                    type: STRING
                  - id: region
                    type: STRING
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);
        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("Duplicate input path [environment.region]");
    }

    @Test
    void formInputs_prefixConflict_failValidation() {
        // Children 'a' and 'a.b' expand to 'grp.a' and 'grp.a.b'; one would nest under the other.
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: grp
                type: FORM
                inputs:
                  - id: a
                    type: STRING
                  - id: a.b
                    type: STRING
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);
        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("Input path 'grp.a' conflicts with 'grp.a.b'; one cannot be nested under the other.");
    }

    @Test
    void formInputs_twoTopLevelFormsSameId_failValidation() {
        // Disjoint children, so expanded paths don't collide — only the top-level duplicate check catches it.
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: environment
                type: FORM
                inputs:
                  - id: region
                    type: STRING
              - id: environment
                type: FORM
                inputs:
                  - id: data_center
                    type: STRING
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);
        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("Duplicate input with name [environment]");
    }

    @Test
    void formInputs_dottedDependsOn_succeeds() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: environment
                type: FORM
                inputs:
                  - id: data_center
                    type: STRING
                  - id: region
                    type: STRING
                    dependsOn:
                      inputs:
                        - environment.data_center
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        assertThat(modelValidator.isValid(flow)).isEmpty();
    }

    @Test
    void formInputs_bareDependsOn_failValidation() {
        // A child must reference a sibling by its full dotted path; a bare ref resolves to no node.
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: environment
                type: FORM
                inputs:
                  - id: data_center
                    type: STRING
                  - id: region
                    type: STRING
                    dependsOn:
                      inputs:
                        - data_center
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);
        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("depends on a non-existent input 'data_center'");
    }

    @Test
    void inputsDependingOnEachOther_failValidation() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: a
                type: STRING
                dependsOn:
                  inputs: [b]
              - id: b
                type: STRING
                dependsOn:
                  inputs: [a]
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);
        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("Cycle dependency detected for input with id 'a': [a, b]");
    }

    @Test
    void formInputs_nestedForm_failValidation() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: outer
                type: FORM
                inputs:
                  - id: inner
                    type: FORM
                    inputs:
                      - id: region
                        type: STRING
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);
        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("A FORM input cannot contain another FORM input; grouping is limited to a single level.");
    }

    @Test
    void formInputs_withDefaults_failValidation() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: environment
                type: FORM
                defaults: "x"
                inputs:
                  - id: region
                    type: STRING
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);
        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("A FORM input groups other inputs and cannot declare a default value or a prefill.");
    }

    @Test
    void formInputs_scheduleMissingFormChildDefault_failValidation() {
        // A FORM child without a default that the Schedule does not supply is flagged by its dotted leaf path
        // (proves schedule-defaults validation expands FORMs to dotted leaves).
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: environment
                type: FORM
                inputs:
                  - id: region
                    type: STRING
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            triggers:
              - id: every_minute
                type: io.kestra.plugin.core.trigger.Schedule
                cron: "*/1 * * * *"
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);
        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("Missing inputs for Schedule Trigger 'every_minute', missing inputs: 'environment.region'");
    }

    @Test
    void formInputs_scheduleSuppliesFormChildByDottedPath_succeeds() {
        // The Schedule supplies the FORM child by its dotted path (same key the resolution path reads), so no violation.
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - id: environment
                type: FORM
                inputs:
                  - id: region
                    type: STRING
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            triggers:
              - id: every_minute
                type: io.kestra.plugin.core.trigger.Schedule
                cron: "*/1 * * * *"
                inputs:
                  environment.region: EU
            """, Flow.class);

        assertThat(modelValidator.isValid(flow)).isEmpty();
    }

    @Test
    void triggerIdExceedingMaxSize_failValidation() {
        // A trigger id longer than 256 chars must fail validation early, before it can overflow the
        // VARCHAR(256) trigger_id DB columns and crash-loop the indexer (see kestra-ee #9268).
        String longId = "a".repeat(257);
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            triggers:
              - id: %s
                type: io.kestra.plugin.core.trigger.Schedule
                cron: "*/1 * * * *"
            """.formatted(longId), Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);
        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("Trigger id must be at most 256 characters");
    }

    @Test
    void triggerIdAtMaxSize_succeeds() {
        // A 256-char trigger id is the maximum the trigger_id columns can hold, so it must pass validation.
        String maxId = "a".repeat(256);
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            triggers:
              - id: %s
                type: io.kestra.plugin.core.trigger.Schedule
                cron: "*/1 * * * *"
            """.formatted(maxId), Flow.class);

        assertThat(modelValidator.isValid(flow)).isEmpty();
    }

    @Test
    void shouldFailValidationForNullInputId() {
        Flow flow = YamlParser.parse("""
            id: test
            namespace: unittest
            inputs:
              - type: STRING
                defaults: value
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: Hello World! 🚀
            """, Flow.class);

        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);
        assertThat(validate).isPresent();
        assertThat(validate.get().getMessage()).contains("inputs[null].id: must not be null");
    }

    private Flow parse(String path) {
        URL resource = TestsUtils.class.getClassLoader().getResource(path);
        assert resource != null;

        File file = new File(resource.getFile());

        return YamlParser.parse(file, Flow.class);
    }

    @Test
    void shouldRejectTaskRunnerWhenTaskIsFlowable() {
        Flow flow = Flow.builder()
            .id(TestsUtils.randomString())
            .namespace(TestsUtils.randomNamespace())
            .tasks(List.of(
                Sequential.builder()
                    .id("seq")
                    .type(Sequential.class.getName())
                    .tasks(List.of(Log.builder().id("log").type(Log.class.getName()).message("hi").build()))
                    .taskRunner(Process.builder().type(Process.class.getName()).build())
                    .build()
            ))
            .build();

        Optional<ConstraintViolationException> violations = modelValidator.isValid(flow);

        assertThat(violations).isPresent();
        assertThat(violations.get().getMessage()).contains("Task 'seq' is a flowable task, so it cannot set a taskRunner.");
    }

    @Test
    void shouldRejectTaskRunnerInOssWhenTaskDoesNotDeclareIt() {
        Flow flow = Flow.builder()
            .id(TestsUtils.randomString())
            .namespace(TestsUtils.randomNamespace())
            .tasks(List.of(
                Log.builder()
                    .id("log")
                    .type(Log.class.getName())
                    .message("hi")
                    .taskRunner(Process.builder().type(Process.class.getName()).build())
                    .build()
            ))
            .build();

        Optional<ConstraintViolationException> violations = modelValidator.isValid(flow);

        assertThat(violations).isPresent();
        assertThat(violations.get().getMessage()).contains("Task 'log' sets a taskRunner, but running a task on a task runner requires the Enterprise Edition.");
    }

    @Test
    void shouldAcceptFlowWhenNoTaskSetsTaskRunner() {
        Flow flow = Flow.builder()
            .id(TestsUtils.randomString())
            .namespace(TestsUtils.randomNamespace())
            .tasks(List.of(Log.builder().id("log").type(Log.class.getName()).message("hi").build()))
            .build();

        assertThat(modelValidator.isValid(flow)).isEmpty();
    }
}
