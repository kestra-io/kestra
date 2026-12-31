package io.kestra.core.runners;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.reactivestreams.Publisher;

import io.kestra.core.encryption.EncryptionService;
import io.kestra.core.exceptions.InputOutputValidationException;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.*;
import io.kestra.core.models.flows.input.ArrayInput;
import io.kestra.core.models.flows.input.BoolInput;
import io.kestra.core.models.flows.input.EmailInput;
import io.kestra.core.models.flows.input.FileInput;
import io.kestra.core.models.flows.input.FloatInput;
import io.kestra.core.models.flows.input.FormInput;
import io.kestra.core.models.flows.input.InputAndValue;
import io.kestra.core.models.flows.input.IntInput;
import io.kestra.core.models.flows.input.IonInput;
import io.kestra.core.models.flows.input.MultiselectInput;
import io.kestra.core.models.flows.input.ReusableInputsInput;
import io.kestra.core.models.flows.input.SecretInput;
import io.kestra.core.models.flows.input.SelectInput;
import io.kestra.core.models.flows.input.StringInput;
import io.kestra.core.models.flows.input.TableFilter;
import io.kestra.core.models.flows.input.TableInput;
import io.kestra.core.models.flows.input.URIInput;
import io.kestra.core.models.flows.input.ValueOption;
import io.kestra.core.models.flows.input.YamlInput;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.common.EncryptedString;
import io.kestra.core.searchable.SearchableData;
import io.kestra.core.searchable.SearchableDataRepositoryInterface;
import io.kestra.core.secret.SecretNotFoundException;
import io.kestra.core.secret.SecretService;
import io.kestra.core.serializers.YamlParser;
import io.kestra.core.services.KVStoreService;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.storages.kv.InternalKVStore;
import io.kestra.core.storages.kv.KVValue;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;

import io.micronaut.context.annotation.Value;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.http.multipart.CompletedAttribute;
import io.micronaut.http.multipart.CompletedFileUpload;
import io.micronaut.http.multipart.CompletedPart;
import io.micronaut.http.multipart.FormFieldMetadata;
import io.micronaut.test.annotation.MockBean;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

@MicronautTest
class FlowInputOutputTest {

    private static final String TEST_SECRET_VALUE = "test-secret-value";
    private static final String TEST_KV_VALUE = "test-kv-value";

    static final Execution DEFAULT_TEST_EXECUTION = Execution.builder()
        .id(IdUtils.create())
        .flowId(IdUtils.create())
        .flowRevision(1)
        .namespace("io.kestra.test")
        .build();

    @Inject
    FlowInputOutput flowInputOutput;

    @Inject
    RestrictedVariableRendererFactory restrictedVariableRendererFactory;

    @Inject
    StorageInterface storageInterface;

    @Inject
    SearchableDataRepositoryInterface searchableDataRepository;

    @Inject
    KVMetadataStateStore kvMetadataStateStore;

    @Value("${kestra.encryption.secret-key}")
    String secretKey;

    @MockBean(SecretService.class)
    SecretService testSecretService() {
        return new SecretService() {
            @Override
            public String findSecret(String tenantId, String namespace, String key) throws SecretNotFoundException {
                return TEST_SECRET_VALUE;
            }
        };
    }

    @MockBean(KVStoreService.class)
    KVStoreService testKVStoreService() {
        KVStoreService kvStoreService = Mockito.mock(KVStoreService.class, Mockito.CALLS_REAL_METHODS);
        Mockito.doAnswer(invocation -> new InternalKVStore(invocation.getArgument(0), invocation.getArgument(1), storageInterface, kvMetadataStateStore) {
            @Override
            public Optional<KVValue> getValue(String key) {
                return Optional.of(new KVValue(TEST_KV_VALUE));
            }
        }
        ).when(kvStoreService).get(Mockito.any(), Mockito.any(), Mockito.any());
        return kvStoreService;
    }

    @Test
    void shouldResolveEnabledInputsGivenInputWithConditionalExpressionMatchingTrue() {
        // Given
        StringInput input1 = StringInput.builder()
            .id("input1")
            .build();
        StringInput input2 = StringInput.builder()
            .id("input2")
            .dependsOn(
                new DependsOn(
                    List.of("input1"),
                    "{{ inputs.input1 equals 'value1' }}"
                )
            )
            .build();

        List<Input<?>> inputs = List.of(input1, input2);

        Map<String, Object> data = Map.of("input1", "value1", "input2", "value2");

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(inputs, null, DEFAULT_TEST_EXECUTION, data);

        // Then
        Assertions.assertEquals(
            List.of(
                new InputAndValue(input1, "value1", true, false, null),
                new InputAndValue(input2, "value2", true, false, null)
            ),
            values
        );
    }

    @Test
    void shouldResolveEnabledInputsGivenInputWithConditionalInputTrue() {
        // Given
        StringInput input1 = StringInput.builder()
            .id("input1")
            .build();
        // ENABLED
        StringInput input2 = StringInput.builder()
            .id("input2")
            .dependsOn(new DependsOn(List.of("input1"), "{{ inputs.input1 equals 'v1' }}"))
            .build();
        // ENABLED
        StringInput input3 = StringInput.builder()
            .id("input3")
            .dependsOn(new DependsOn(List.of("input2"), null))
            .build();
        List<Input<?>> inputs = List.of(input1, input2, input3);

        Map<String, Object> data = Map.of("input1", "v1", "input2", "v2", "input3", "v3");

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(inputs, null, DEFAULT_TEST_EXECUTION, data);

        // Then
        Assertions.assertEquals(
            List.of(
                new InputAndValue(input1, "v1", true, false, null),
                new InputAndValue(input2, "v2", true, false, null),
                new InputAndValue(input3, "v3", true, false, null)
            ),
            values
        );
    }

    @Test
    void shouldResolveDisabledInputsGivenInputWithConditionalInputFalse() {
        // Given
        StringInput input1 = StringInput.builder()
            .id("input1")
            .build();
        // DISABLED
        StringInput input2 = StringInput.builder()
            .id("input2")
            .dependsOn(new DependsOn(List.of("input1"), "{{ inputs.input1 equals '???' }}"))
            .build();
        // DISABLED
        StringInput input3 = StringInput.builder()
            .id("input3")
            .dependsOn(new DependsOn(List.of("input2"), null))
            .build();
        List<Input<?>> inputs = List.of(input1, input2, input3);

        Map<String, Object> data = Map.of("input1", "v1", "input2", "v2", "input3", "v3");

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(inputs, null, DEFAULT_TEST_EXECUTION, data);

        // Then
        Assertions.assertEquals(
            List.of(
                new InputAndValue(input1, "v1", true, false, null),
                new InputAndValue(input2, "v2", false, false, null),
                new InputAndValue(input3, "v3", false, false, null)
            ),
            values
        );
    }

    @Test
    void shouldResolveDisabledInputsGivenInputWithConditionalExpressionMatchingFalse() {
        // Given
        StringInput input1 = StringInput.builder()
            .id("input1")
            .build();
        StringInput input2 = StringInput.builder()
            .id("input2")
            .dependsOn(
                new DependsOn(
                    List.of("input1"),
                    "{{ inputs.input1 equals 'dummy' }}"
                )
            )
            .build();

        List<Input<?>> inputs = List.of(input1, input2);

        Map<String, Object> data = Map.of("input1", "value1", "input2", "value2");

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(inputs, null, DEFAULT_TEST_EXECUTION, data);

        // Then
        Assertions.assertEquals(
            List.of(
                new InputAndValue(input1, "value1", true, false, null),
                new InputAndValue(input2, "value2", false, false, null)
            ),
            values
        );
    }

    @Test
    void shouldResolveDisabledInputsGivenInputWithErroneousConditionalExpression() {
        // Given
        StringInput input1 = StringInput.builder()
            .id("input1")
            .build();
        StringInput input2 = StringInput.builder()
            .id("input2")
            .dependsOn(
                new DependsOn(
                    List.of("input1"),
                    "{{ inputs.dummy equals 'dummy' }}"
                )
            )
            .build();

        List<Input<?>> inputs = List.of(input1, input2);

        Map<String, Object> data = Map.of("input1", "value1", "input2", "value2");

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(inputs, null, DEFAULT_TEST_EXECUTION, data);

        // Then
        Assertions.assertEquals(2, values.size());
        Assertions.assertFalse(values.get(1).enabled());
        Assertions.assertNotNull(values.get(1).exceptions());
    }

    @Test
    void shouldNotUploadFileInputAfterValidation() {
        // Given
        FileInput input = FileInput
            .builder()
            .id("input")
            .type(Type.FILE)
            .build();

        Publisher<CompletedPart> data = Mono.just(memoryCompletedFileUpload("input", "input", "???".getBytes(StandardCharsets.UTF_8)));

        // When
        List<InputAndValue> values = flowInputOutput.validateExecutionInputs(List.of(input), null, DEFAULT_TEST_EXECUTION, data).block();

        // Then
        Assertions.assertNull(values.getFirst().exceptions());
        Assertions.assertFalse(storageInterface.exists(MAIN_TENANT, null, URI.create(values.getFirst().value().toString())));
    }

    @Test
    void resolveInputsWithStrictDefaultTyping() {
        // Given
        StringInput input1 = StringInput.builder()
            .id("input1")
            .type(Type.STRING)
            .validator("\\d")
            .defaults(Property.ofValue("0"))
            .required(false)
            .build();
        IntInput input2 = IntInput.builder()
            .type(Type.INT)
            .id("input2")
            .defaults(Property.ofValue(0))
            .required(false)
            .build();

        List<Input<?>> inputs = List.of(input1, input2);

        Map<String, Object> data = Map.of("input42", "foo");

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(inputs, null, DEFAULT_TEST_EXECUTION, data);

        // Then
        Assertions.assertEquals(
            List.of(
                new InputAndValue(input1, "0", true, true, null),
                new InputAndValue(input2, 0, true, true, null)
            ),
            values
        );
    }

    @Test
    void resolveInputsGivenDefaultExpressions() {
        // Given
        StringInput input1 = StringInput.builder()
            .id("input1")
            .type(Type.STRING)
            .defaults(Property.ofExpression("{{ 'hello' }}"))
            .required(false)
            .build();
        StringInput input2 = StringInput.builder()
            .id("input2")
            .type(Type.STRING)
            .defaults(Property.ofExpression("{{ inputs.input1 }}_world"))
            .required(false)
            .dependsOn(new DependsOn(List.of("input1"), null))
            .build();

        List<Input<?>> inputs = List.of(input1, input2);

        Map<String, Object> data = Map.of("input42", "foo");

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(inputs, null, DEFAULT_TEST_EXECUTION, data);

        // Then
        Assertions.assertEquals(
            List.of(
                new InputAndValue(input1, "hello", true, true, null),
                new InputAndValue(input2, "hello_world", true, true, null)
            ),
            values
        );
    }

    @Test
    void shouldObfuscateSecretsWhenValidatingInputs() {
        // Given
        StringInput input = StringInput.builder()
            .id("input")
            .type(Type.STRING)
            .defaults(Property.ofExpression("{{ secret('???') }}"))
            .required(false)
            .build();

        // When
        List<InputAndValue> results = flowInputOutput.validateExecutionInputs(List.of(input), null, DEFAULT_TEST_EXECUTION, Mono.empty()).block();

        // Then
        Assertions.assertEquals("******", results.getFirst().value());
    }

    @Test
    void shouldComputeOnRealSecretValueAndMaskOnlyTheOutputWhenValidatingInputs() {
        // Given
        StringInput length = StringInput.builder()
            .id("length")
            .type(Type.STRING)
            .defaults(Property.ofExpression("{{ secret('???') | length }}"))
            .required(false)
            .build();
        StringInput prefixed = StringInput.builder()
            .id("prefixed")
            .type(Type.STRING)
            .defaults(Property.ofExpression("prefix-{{ secret('???') }}"))
            .required(false)
            .build();

        // When
        List<InputAndValue> results = flowInputOutput.validateExecutionInputs(List.of(length, prefixed), null, DEFAULT_TEST_EXECUTION, Mono.empty()).block();

        // Then
        assertThat(results.get(0).value()).isEqualTo(String.valueOf(TEST_SECRET_VALUE.length()));
        assertThat(results.get(1).value()).isEqualTo("prefix-******");
    }

    @Test
    void shouldComputeOnRealSecretValueOfDependencyWhenValidatingInputs() {
        // Given
        StringInput dependency = StringInput.builder()
            .id("dependency")
            .type(Type.STRING)
            .defaults(Property.ofExpression("{{ secret('???') }}"))
            .required(false)
            .build();
        StringInput dependent = StringInput.builder()
            .id("dependent")
            .type(Type.STRING)
            .dependsOn(new DependsOn(List.of("dependency"), null))
            .defaults(Property.ofExpression("{{ inputs.dependency | length }}"))
            .required(false)
            .build();

        // When
        List<InputAndValue> results = flowInputOutput.validateExecutionInputs(List.of(dependency, dependent), null, DEFAULT_TEST_EXECUTION, Mono.empty()).block();

        // Then
        assertThat(results.get(0).value()).isEqualTo("******");
        assertThat(results.get(1).value()).isEqualTo(String.valueOf(TEST_SECRET_VALUE.length()));
    }

    @Test
    void shouldMaskSecretInputsReferencedByAnotherInputWhenValidatingInputs() {
        // Given
        SecretInput password = SecretInput.builder()
            .id("password")
            .type(Type.SECRET)
            .required(false)
            .build();
        StringInput dependent = StringInput.builder()
            .id("dependent")
            .type(Type.STRING)
            .dependsOn(new DependsOn(List.of("password"), null))
            .description("Password: {{ inputs.password }}")
            .defaults(Property.ofExpression("value-{{ inputs.password }}"))
            .required(false)
            .build();

        // When
        List<InputAndValue> results = flowInputOutput.resolveResumeInputs(List.of(password, dependent), null, DEFAULT_TEST_EXECUTION, Map.of("password", "hunter2-plain"));

        // Then
        InputAndValue result = results.get(1);
        assertThat(String.valueOf(result.value())).doesNotContain("hunter2-plain");
        assertThat(result.input().getDescription()).doesNotContain("hunter2-plain");
        assertThat(String.valueOf(results.get(0).value())).doesNotContain("hunter2-plain");
    }

    @Test
    void shouldMaskSecretsInErrorMessagesWhenValidatingInputs() {
        // Given
        IntInput input = IntInput.builder()
            .id("input")
            .type(Type.INT)
            .defaults(Property.ofExpression("{{ secret('???') }}"))
            .required(false)
            .build();

        // When
        List<InputAndValue> results = flowInputOutput.validateExecutionInputs(List.of(input), null, DEFAULT_TEST_EXECUTION, Mono.empty()).block();

        // Then
        assertThat(results.getFirst().exceptions()).isNotEmpty();
        assertThat(results.getFirst().exceptions()).noneMatch(e -> e.getMessage().contains(TEST_SECRET_VALUE));
    }

    @Test
    void shouldNotMaskSecretsWhenReadingExecutionInputs() {
        // Given
        StringInput secret = StringInput.builder()
            .id("secret")
            .type(Type.STRING)
            .defaults(Property.ofExpression("{{ secret('???') }}"))
            .required(false)
            .build();
        StringInput length = StringInput.builder()
            .id("length")
            .type(Type.STRING)
            .defaults(Property.ofExpression("{{ secret('???') | length }}"))
            .required(false)
            .build();

        // When
        Map<String, Object> inputs = flowInputOutput.readExecutionInputs(List.of(secret, length), null, DEFAULT_TEST_EXECUTION, Mono.empty()).block();

        // Then
        assertThat(inputs).containsEntry("secret", TEST_SECRET_VALUE);
        assertThat(inputs).containsEntry("length", String.valueOf(TEST_SECRET_VALUE.length()));
    }

    @Test
    void shouldReadNoSecretKvOrLocalFileWhenResolvingInputsForAPreview() {
        // Given
        StringInput secret = StringInput.builder()
            .id("secret")
            .type(Type.STRING)
            .defaults(Property.ofExpression("prefix-{{ secret('???') }}"))
            .required(false)
            .build();
        StringInput kv = StringInput.builder()
            .id("kv")
            .type(Type.STRING)
            .defaults(Property.ofExpression("{{ kv('???') }}"))
            .required(false)
            .build();
        FileInput file = FileInput.builder().id("file").type(Type.FILE).build();
        ArrayInput files = ArrayInput.builder().id("files").type(Type.ARRAY).itemType(Type.FILE).build();
        TableInput reports = TableInput.builder().id("reports").type(Type.TABLE).columns(List.of(FileInput.builder().id("report").type(Type.FILE).build())).build();
        TableInput reportsAsJson = TableInput.builder().id("reportsAsJson").type(Type.TABLE).columns(reports.getColumns()).build();
        Map<String, Object> data = Map.of(
            "file", "/tmp/kestra-preview-not-read.csv",
            "files", List.of("/tmp/kestra-preview-not-read.csv"),
            "reports", List.of(Map.of("report", "/tmp/kestra-preview-not-read.csv")),
            "reportsAsJson", "[{\"report\": \"/tmp/kestra-preview-not-read.csv\"}]"
        );

        // When
        List<InputAndValue> results = flowInputOutput.resolveInputsMasked(
            List.of(secret, kv, file, files, reports, reportsAsJson), null, DEFAULT_TEST_EXECUTION, data, restrictedVariableRendererFactory.createOrGet()
        );

        // Then
        assertThat(results.subList(0, 2)).allSatisfy(result ->
        {
            assertThat(result.value()).isNull();
            assertThat(result.exceptions()).singleElement().matches(InputOutputValidationException::isRenderError);
        });
        assertThat(results.subList(2, 6)).extracting(InputAndValue::value).containsExactly(data.get("file"), data.get("files"), data.get("reports"), data.get("reportsAsJson"));
        assertThat(results.subList(2, 6)).allSatisfy(result -> assertThat(result.exceptions()).isNullOrEmpty());
    }

    @Test
    void shouldMaskSecretsOnlyWhenResolvingInputsMasked() {
        // Given
        StringInput secret = StringInput.builder()
            .id("secret")
            .type(Type.STRING)
            .defaults(Property.ofExpression("{{ secret('???') }}"))
            .required(false)
            .build();

        // When
        List<InputAndValue> masked = flowInputOutput.resolveInputsMasked(List.of(secret), null, DEFAULT_TEST_EXECUTION, Map.of());
        List<InputAndValue> plain = flowInputOutput.resolveInputsWithPlainTextSecrets(List.of(secret), null, DEFAULT_TEST_EXECUTION, Map.of());

        // Then
        assertThat(masked.getFirst().value()).isEqualTo("******");
        assertThat(plain.getFirst().value()).isEqualTo(TEST_SECRET_VALUE);
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void shouldMaskSecretsWhenRenderingResumeDescriptions(boolean validateSubmittedInputs) {
        StringInput input = StringInput.builder()
            .id("input")
            .type(Type.STRING)
            .description("Secret: {{ secret('???') }}")
            .defaults(Property.ofValue("{{ secret('???') }}"))
            .required(false)
            .build();

        var results = validateSubmittedInputs
            ? flowInputOutput.validateResumeInputs(List.of(input), null, DEFAULT_TEST_EXECUTION, Mono.empty()).block()
            : flowInputOutput.resolveResumeInputs(List.of(input), null, DEFAULT_TEST_EXECUTION, Map.of());

        assertThat(results.getFirst().input().getDescription()).isEqualTo("Secret: ******");
        assertThat(results.getFirst().exceptions()).isNull();
        assertThat(results.getFirst().value()).isEqualTo("******");
        assertThat(input.getDescription()).isEqualTo("Secret: {{ secret('???') }}");
    }

    @ParameterizedTest
    @ValueSource(strings = { "Use `{{ trigger.date }}`", "{{ thisFunctionDoesNotExist() }}" })
    void shouldPreserveResumeDescriptionsWhenRenderingFails(String description) {
        StringInput input = StringInput.builder()
            .id("input")
            .type(Type.STRING)
            .description(description)
            .required(false)
            .build();

        var results = flowInputOutput.validateResumeInputs(List.of(input), null, DEFAULT_TEST_EXECUTION, Mono.empty()).block();

        assertThat(results.getFirst().input().getDescription()).isEqualTo(description);
        assertThat(results.getFirst().exceptions()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = { "{{ 1 + 1 }}", "Use `{{ trigger.date }}`" })
    void shouldKeepDescriptionsLiteralWhenValidatingRegularFlowInputs(String description) {
        StringInput input = StringInput.builder()
            .id("input")
            .type(Type.STRING)
            .description(description)
            .required(false)
            .build();

        var results = flowInputOutput.validateExecutionInputs(List.of(input), null, DEFAULT_TEST_EXECUTION, Mono.empty()).block();

        assertThat(results.getFirst().input().getDescription()).isEqualTo(description);
        assertThat(results.getFirst().exceptions()).isNull();
        assertThat(flowInputOutput.readExecutionInputs(List.of(input), null, DEFAULT_TEST_EXECUTION, Mono.empty()).block()).containsEntry("input", null);
    }

    @Test
    void shouldObfuscateSecretsWhenValidatingInputsDeclaredAfterTheirDependent() {
        // Given: the dependent input is declared first, so its dependency is resolved through the dependency path
        StringInput dependent = StringInput.builder()
            .id("dependent")
            .type(Type.STRING)
            .dependsOn(new DependsOn(List.of("dependency"), null))
            .required(false)
            .build();
        StringInput dependency = StringInput.builder()
            .id("dependency")
            .type(Type.STRING)
            .defaults(Property.ofExpression("{{ secret('???') }}"))
            .required(false)
            .build();

        // When
        List<InputAndValue> results = flowInputOutput.validateExecutionInputs(List.of(dependent, dependency), null, DEFAULT_TEST_EXECUTION, Mono.empty()).block();

        // Then
        assertThat(results).filteredOn(it -> it.input().getId().equals("dependency"))
            .singleElement()
            .extracting(InputAndValue::value)
            .isEqualTo("******");
    }

    @Test
    void shouldNotObfuscateSecretsInSelectWhenValidatingInputs() {
        // Given
        MultiselectInput input = MultiselectInput.builder()
            .id("input")
            .type(Type.MULTISELECT)
            .expression("{{ [secret('???')] }}")
            .required(false)
            .build();

        // When
        List<InputAndValue> results = flowInputOutput.validateExecutionInputs(List.of(input), null, DEFAULT_TEST_EXECUTION, Mono.empty()).block();

        // Then
        Assertions.assertEquals(TEST_SECRET_VALUE, ((MultiselectInput) results.getFirst().input()).getValues().getFirst().value());
    }

    @Test
    void shouldSaveOnlySearchableInputsWhenReadingExecutionInputs() {
        // Given
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Execution execution = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenant)
            .flowId("test-flow")
            .flowRevision(1)
            .namespace("io.kestra.test")
            .build();
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(
                List.of(
                    StringInput.builder().id("orderId").type(Type.STRING).searchable(true).build(),
                    ArrayInput.builder().id("orderIds").type(Type.ARRAY).itemType(Type.STRING).searchable(true).build(),
                    StringInput.builder().id("ignored").type(Type.STRING).build()
                )
            )
            .build();

        // When
        flowInputOutput.readExecutionInputs(flow, execution, Map.of("orderId", "ORD-1", "orderIds", List.of("ORD-2", "ORD-3"), "ignored", "x"));

        // Then
        assertThat(searchableDataRepository.findById(tenant, execution.getId(), "orderId")).contains(new SearchableData(tenant, execution.getId(), "orderId", "ORD-1"));
        assertThat(searchableDataRepository.findExecutionIds(tenant, "orderIds", QueryFilter.Op.IN, List.of("ORD-2", "ORD-3"), 10)).containsExactly(execution.getId());
        assertThat(searchableDataRepository.findById(tenant, execution.getId(), "ignored")).isEmpty();
    }

    @Test
    void shouldNotSaveSearchableInputsWhenAnotherInputIsInvalid() {
        // Given
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Execution execution = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenant)
            .flowId("test-flow")
            .flowRevision(1)
            .namespace("io.kestra.test")
            .build();
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(
                List.of(
                    StringInput.builder().id("orderId").type(Type.STRING).searchable(true).build(),
                    IntInput.builder().id("count").type(Type.INT).required(true).build()
                )
            )
            .build();

        // When / Then
        assertThatThrownBy(() -> flowInputOutput.readExecutionInputs(flow, execution, Map.of("orderId", "ORD-1")))
            .isInstanceOf(InputOutputValidationException.class);
        assertThat(searchableDataRepository.findById(tenant, execution.getId(), "orderId")).isEmpty();
    }

    @Test
    void shouldNotSaveSearchableInputsWhenExecutionIsRejectedBeforeIndexing() {
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Execution execution = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenant)
            .flowId("test-flow")
            .flowRevision(1)
            .namespace("io.kestra.test")
            .build();
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(List.of(StringInput.builder().id("orderId").type(Type.STRING).searchable(true).build()))
            .build();

        assertThatThrownBy(
            () -> flowInputOutput.readExecutionInputs(flow.getInputs(), flow, execution, Map.of("orderId", "ORD-1"), _ ->
            {
                throw new IllegalStateException("rejected");
            })
        ).isInstanceOf(IllegalStateException.class);
        assertThat(searchableDataRepository.findById(tenant, execution.getId(), "orderId")).isEmpty();
    }

    @Test
    void shouldSkipExpressionRenderingWhenReadingInputsWithCustomValueAllowed() {
        // Given
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(
                List.of(
                    SelectInput.builder()
                        .id("select")
                        .type(Type.SELECT)
                        .expression("{{ thisFunctionDoesNotExist() }}")
                        .allowCustomValue(true)
                        .build()
                )
            )
            .build();

        // When
        Map<String, Object> result = flowInputOutput.readExecutionInputs(flow, DEFAULT_TEST_EXECUTION, Map.of("select", "custom"));

        // Then
        assertThat(result).containsEntry("select", "custom");
    }

    @Test
    void shouldFailRenderingExpressionWhenReadingInputsWithoutValue() {
        // Given
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(
                List.of(
                    SelectInput.builder()
                        .id("select")
                        .type(Type.SELECT)
                        .expression("{{ thisFunctionDoesNotExist() }}")
                        .allowCustomValue(true)
                        .required(false)
                        .build()
                )
            )
            .build();

        // When / Then
        assertThatThrownBy(() -> flowInputOutput.readExecutionInputs(flow, DEFAULT_TEST_EXECUTION, Map.of()))
            .isInstanceOf(InputOutputValidationException.class)
            .hasMessageContaining("Cannot render 'expression'");
    }

    @Test
    void shouldStillRenderExpressionWhenValidatingInputsWithCustomValueAllowed() {
        // Given
        SelectInput input = SelectInput.builder()
            .id("select")
            .type(Type.SELECT)
            .expression("{{ ['a', 'b'] }}")
            .allowCustomValue(true)
            .required(false)
            .build();

        // When
        List<InputAndValue> results = flowInputOutput.resolveInputsMasked(List.of(input), null, DEFAULT_TEST_EXECUTION, Map.of("select", "custom"));

        // Then
        assertThat(((SelectInput) results.getFirst().input()).getValues()).extracting(ValueOption::value).containsExactly("a", "b");
    }

    @Test
    void shouldNotObfuscateSecretsWhenReadingInputs() {
        // Given
        StringInput input = StringInput.builder()
            .id("input")
            .type(Type.STRING)
            .defaults(Property.ofExpression("{{ secret('???') }}"))
            .required(false)
            .build();

        // When
        Map<String, Object> results = flowInputOutput.readExecutionInputs(List.of(input), null, DEFAULT_TEST_EXECUTION, Mono.empty()).block();

        // Then
        Assertions.assertEquals(TEST_SECRET_VALUE, results.get("input"));
    }

    @Test
    void shouldEvaluateExpressionOnDefaultsUsingKVFunction() {
        // Given
        StringInput input = StringInput.builder()
            .id("input")
            .type(Type.STRING)
            .defaults(Property.ofExpression("{{ kv('???') }}"))
            .required(false)
            .build();

        // When
        Map<String, Object> results = flowInputOutput.readExecutionInputs(List.of(input), null, DEFAULT_TEST_EXECUTION, Mono.empty()).block();

        // Then
        assertThat(results.get("input")).isEqualTo(TEST_KV_VALUE);
    }

    @Test
    void shouldGetDefaultWhenPassingNoDataForRequiredInput() {
        // Given
        StringInput input = StringInput.builder()
            .id("input")
            .type(Type.STRING)
            .defaults(Property.ofValue("default"))
            .build();

        // When
        Map<String, Object> results = flowInputOutput.readExecutionInputs(List.of(input), null, DEFAULT_TEST_EXECUTION, Mono.empty()).block();

        // Then
        assertThat(results.get("input")).isEqualTo("default");
    }

    @Test
    void shouldParseIonTextIntoStructuredValues() {
        // Given
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(
                List.of(
                    IonInput.builder().id("record").type(Type.ION).build(),
                    IonInput.builder().id("items").type(Type.ION).build()
                )
            )
            .build();

        // When
        Map<String, Object> result = flowInputOutput.readExecutionInputs(
            flow,
            DEFAULT_TEST_EXECUTION,
            Map.of(
                "record", "{name:\"Ada\",nested:{active:true}}",
                "items", "[\"one\",\"two\"]"
            )
        );

        // Then
        assertThat(result.get("record")).isEqualTo(
            Map.of("name", "Ada", "nested", Map.of("active", true))
        );
        assertThat(result.get("items")).isEqualTo(List.of("one", "two"));
    }

    @Test
    void shouldPassThroughStructuredIonValues() {
        // Given
        Map<String, Object> record = Map.of("name", "Ada");
        List<String> items = List.of("one", "two");
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(
                List.of(
                    IonInput.builder().id("record").type(Type.ION).build(),
                    IonInput.builder().id("items").type(Type.ION).build()
                )
            )
            .build();

        // When
        Map<String, Object> result = flowInputOutput.readExecutionInputs(
            flow,
            DEFAULT_TEST_EXECUTION,
            Map.of("record", record, "items", items)
        );

        // Then
        assertThat(result).containsEntry("record", record).containsEntry("items", items);
    }

    @Test
    void shouldParseIonTextDefaultIntoStructuredValue() {
        // Given
        IonInput input = IonInput.builder()
            .id("record")
            .type(Type.ION)
            .defaults(Property.ofValue("{name:\"Ada\"}"))
            .build();
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(List.of(input))
            .build();

        // When
        Map<String, Object> result = flowInputOutput.readExecutionInputs(
            flow,
            DEFAULT_TEST_EXECUTION,
            Map.of()
        );

        // Then
        assertThat(result.get("record")).isEqualTo(Map.of("name", "Ada"));
    }

    @Test
    void shouldFlagRenderFailuresAsRenderErrorsButNotValueErrors() {
        // A dynamic-values input whose expression fails to render -> the field is broken (render error)
        MultiselectInput brokenExpression = MultiselectInput.builder()
            .id("brokenExpression")
            .type(Type.MULTISELECT)
            .expression("{{ thisFunctionDoesNotExist() }}")
            .required(false)
            .build();
        // An input whose `defaults` Pebble expression fails to render -> also a render error
        StringInput brokenDefault = StringInput.builder()
            .id("brokenDefault")
            .type(Type.STRING)
            .defaults(Property.ofExpression("{{ thisFunctionDoesNotExist() }}"))
            .required(false)
            .build();
        // A required input left empty -> a value error, NOT a render error
        StringInput requiredMissing = StringInput.builder()
            .id("requiredMissing")
            .type(Type.STRING)
            .required(true)
            .build();

        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(brokenExpression, brokenDefault, requiredMissing), null, DEFAULT_TEST_EXECUTION, Map.of()
        );

        assertThat(values.get(0).exceptions())
            .as("expression render failure is a render error")
            .isNotEmpty()
            .allMatch(InputOutputValidationException::isRenderError);
        assertThat(values.get(1).exceptions())
            .as("defaults render failure is a render error")
            .isNotEmpty()
            .allMatch(InputOutputValidationException::isRenderError);
        assertThat(values.get(2).exceptions())
            .as("a required-but-empty input is a value error, not a render error")
            .isNotEmpty()
            .noneMatch(InputOutputValidationException::isRenderError);
    }

    @Test
    void shouldResolveZeroByteFileUpload() {
        CompletedFileUpload fileUpload = memoryCompletedFileUpload("empty_file", "empty.txt", new byte[0]);

        Execution execution = Execution.builder()
            .id(IdUtils.create())
            .tenantId("unit_test_tenant")
            .namespace("io.kestra.unittest")
            .flowId("unittest")
            .flowRevision(1)
            .state(new State())
            .build();

        reactor.core.publisher.Mono<Map<String, Object>> result = flowInputOutput.readExecutionInputs(
            List.of(
                io.kestra.core.models.flows.input.FileInput.builder().id("empty_file").type(Type.FILE).build()
            ),
            Flow.builder().id("unittest").namespace("io.kestra.unittest").build(),
            execution,
            reactor.core.publisher.Flux.just(fileUpload)
        );

        Map<String, Object> outputs = result.block();

        Assertions.assertNotNull(outputs);
        Assertions.assertTrue(outputs.containsKey("empty_file"));
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            "kestra:///io/kestra/tests/executions/abc/tasks/hello/run1/results.ion",
            "jdbc:duckdb:",
            "file:///tmp/myfile.csv",
            "http://localhost:8080/api",
            "nsfile:///file.txt"
        }
    )
    void shouldAcceptValidUriInputs(String validUri) {
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(
                List.of(
                    URIInput.builder().id("uri").type(Type.URI).required(true).build()
                )
            )
            .build();

        Map<String, Object> result = flowInputOutput.readExecutionInputs(flow, DEFAULT_TEST_EXECUTION, Map.of("uri", validUri));

        assertThat(result.get("uri")).isEqualTo(validUri);
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            "justastring",
            "not a uri",
            ""
        }
    )
    void shouldRejectInvalidUriInputs(String invalidUri) {
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(
                List.of(
                    URIInput.builder().id("uri").type(Type.URI).required(true).build()
                )
            )
            .build();

        Assertions.assertThrows(
            InputOutputValidationException.class,
            () -> flowInputOutput.readExecutionInputs(flow, DEFAULT_TEST_EXECUTION, Map.of("uri", invalidUri))
        );
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            "kestra:///io/kestra/tests/executions/abc/tasks/hello/run1/results.ion",
            "jdbc:duckdb:",
            "file:///tmp/myfile.csv",
            "http://localhost:8080/api",
            "nsfile:///file.txt"
        }
    )
    void shouldAcceptValidUriOutputs(String validUri) {
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .outputs(
                List.of(
                    Output.builder().id("duck").type(OutputType.URI).build()
                )
            )
            .build();

        Map<String, Object> result = flowInputOutput.typedOutputs(flow, DEFAULT_TEST_EXECUTION, Map.of("duck", validUri));

        assertThat(result.get("duck")).isEqualTo(validUri);
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            "justastring",
            "not a uri",
            ""
        }
    )
    void shouldRejectInvalidUriOutputs(String invalidUri) {
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .outputs(
                List.of(
                    Output.builder().id("duck").type(OutputType.URI).build()
                )
            )
            .build();

        Assertions.assertThrows(
            InputOutputValidationException.class,
            () -> flowInputOutput.typedOutputs(flow, DEFAULT_TEST_EXECUTION, Map.of("duck", invalidUri))
        );
    }

    @Test
    void shouldKeepTheValueOfAnOutputWhenItsTypeIsNoLongerKnown() {
        Flow flow = YamlParser.parse("""
            id: test-flow
            namespace: io.kestra.test
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hi
            outputs:
              - id: choices
                type: MULTISELECT
                value: "{{ outputs.hello }}"
            """, Flow.class);

        Map<String, Object> result = flowInputOutput.typedOutputs(flow, DEFAULT_TEST_EXECUTION, Map.of("choices", List.of("a", "b")));

        assertThat(result.get("choices")).isEqualTo(List.of("a", "b"));
    }

    @Test
    void shouldFailWhenRequiredOutputIsNull() {
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .outputs(List.of(Output.builder().id("duck").type(OutputType.STRING).build()))
            .build();

        assertThatThrownBy(() -> flowInputOutput.typedOutputs(flow, DEFAULT_TEST_EXECUTION, Map.of()))
            .isInstanceOf(InputOutputValidationException.class)
            .hasMessageContaining("Output 'duck' is required");
    }

    @Test
    void shouldAcceptNullOutputWhenNotRequired() {
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .outputs(List.of(Output.builder().id("duck").type(OutputType.STRING).required(false).build()))
            .build();

        Map<String, Object> result = flowInputOutput.typedOutputs(flow, DEFAULT_TEST_EXECUTION, Map.of());

        assertThat(result.get("duck")).isNull();
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldEncryptSecretOutputs() throws GeneralSecurityException {
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .outputs(
                List.of(
                    Output.builder().id("secret").type(OutputType.SECRET).build()
                )
            )
            .build();

        Map<String, Object> result = flowInputOutput.typedOutputs(flow, DEFAULT_TEST_EXECUTION, Map.of("secret", TEST_SECRET_VALUE));

        assertThat(result.get("secret")).isInstanceOf(Map.class);
        Map<String, String> encryptedOutput = (Map<String, String>) result.get("secret");
        assertThat(encryptedOutput.get("type")).isEqualTo(EncryptedString.TYPE);
        assertThat(encryptedOutput.get("value")).isNotEqualTo(TEST_SECRET_VALUE);
        assertThat(EncryptionService.decrypt(secretKey, encryptedOutput.get("value"))).isEqualTo(TEST_SECRET_VALUE);
    }

    @Test
    void shouldReadStringInputGivenExecutionIdWithoutExecution() {
        // Given
        var executionId = IdUtils.create();
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(List.of(StringInput.builder().id("greeting").required(true).build()))
            .build();

        // When
        Map<String, Object> result = flowInputOutput
            .readExecutionInputs(
                flow, executionId,
                Flux.just(memoryCompletedPart("greeting", "hello".getBytes(StandardCharsets.UTF_8)))
            )
            .block();

        // Then
        assertThat(result).containsEntry("greeting", "hello");
    }

    @Test
    void shouldStoreFileInputUnderProvidedExecutionId() {
        // Given
        var executionId = IdUtils.create();
        Flow flow = Flow.builder()
            .id("test-flow")
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.test")
            .inputs(List.of(FileInput.builder().id("upload").type(Type.FILE).required(true).build()))
            .build();

        // When
        Map<String, Object> result = flowInputOutput
            .readExecutionInputs(
                flow, executionId,
                Flux.just(memoryCompletedFileUpload("upload", "data.csv", "col1,col2".getBytes(StandardCharsets.UTF_8)))
            )
            .block();

        // Then
        assertThat(result.get("upload")).isInstanceOf(URI.class);
        assertThat(result.get("upload").toString()).contains(executionId);
    }

    @Test
    void shouldRejectFileInputPointingToUnauthorizedHostPath() throws Exception {
        // Given
        Path unauthorizedHostFile = Files.createTempFile("lfi-repro", ".txt");
        Files.writeString(unauthorizedHostFile, "root:x:0:0:root:/root:/bin/bash");

        Flow flow = Flow.builder()
            .id("lfi-child")
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.test")
            .inputs(List.of(FileInput.builder().id("d").type(Type.FILE).required(true).build()))
            .build();

        try {
            // When / Then
            assertThatThrownBy(() -> flowInputOutput.readExecutionInputs(flow, DEFAULT_TEST_EXECUTION, Map.of("d", unauthorizedHostFile.toString())))
                .isInstanceOf(InputOutputValidationException.class)
                .hasMessageContaining("is not authorized")
                .hasMessageContaining(LocalPath.ALLOWED_PATHS_CONFIG);
        } finally {
            Files.deleteIfExists(unauthorizedHostFile);
        }
    }

    @Test
    void shouldRejectFileInputPointingToASymlinkEscapingAnAllowedPath() throws Exception {
        // Given
        Path unauthorizedTarget = Files.createTempFile("lfi-repro-target", ".txt");
        Files.writeString(unauthorizedTarget, "root:x:0:0:root:/root:/bin/bash");
        Path linkInsideAllowedPath = Path.of("build/resources/test").toRealPath().resolve("lfi-repro-link.txt");
        Files.deleteIfExists(linkInsideAllowedPath);
        Files.createSymbolicLink(linkInsideAllowedPath, unauthorizedTarget);

        Flow flow = Flow.builder()
            .id("lfi-child")
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.test")
            .inputs(List.of(FileInput.builder().id("d").type(Type.FILE).required(true).build()))
            .build();

        try {
            // When / Then
            assertThatThrownBy(() -> flowInputOutput.readExecutionInputs(flow, DEFAULT_TEST_EXECUTION, Map.of("d", linkInsideAllowedPath.toString())))
                .isInstanceOf(InputOutputValidationException.class)
                .hasMessageContaining("is not authorized")
                .hasMessageNotContaining(unauthorizedTarget.getFileName().toString());
        } finally {
            Files.deleteIfExists(linkInsideAllowedPath);
            Files.deleteIfExists(unauthorizedTarget);
        }
    }

    @Test
    void shouldReportMissingHostFileForFileInputWhenPathIsAllowed() {
        // Given
        Flow flow = Flow.builder()
            .id("lfi-child")
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.test")
            .inputs(List.of(FileInput.builder().id("d").type(Type.FILE).required(true).build()))
            .build();

        // When / Then
        assertThatThrownBy(() -> flowInputOutput.readExecutionInputs(flow, DEFAULT_TEST_EXECUTION, Map.of("d", "build/resources/test/nope.txt")))
            .isInstanceOf(InputOutputValidationException.class)
            .hasMessageContaining("does not exist");
    }

    @Test
    void shouldNotTellWhetherHostFileExistsForFileInputWhenPathIsNotAllowed() {
        // Given
        Flow flow = Flow.builder()
            .id("lfi-child")
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.test")
            .inputs(List.of(FileInput.builder().id("d").type(Type.FILE).required(true).build()))
            .build();

        // When / Then
        assertThatThrownBy(() -> flowInputOutput.readExecutionInputs(flow, DEFAULT_TEST_EXECUTION, Map.of("d", "/nonexistent/nope.txt")))
            .isInstanceOf(InputOutputValidationException.class)
            .hasMessageContaining("is not authorized")
            .hasMessageNotContaining("does not exist");
    }

    @ParameterizedTest
    @ValueSource(strings = { "build.gradle", "nope.txt", "\ud800" })
    void shouldNotDiscloseWorkingDirectoryForFileInputWhenPathIsRelative(String path) {
        // Given
        Flow flow = Flow.builder()
            .id("lfi-child")
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.test")
            .inputs(List.of(FileInput.builder().id("d").type(Type.FILE).required(true).build()))
            .build();

        // When / Then
        assertThatThrownBy(() -> flowInputOutput.readExecutionInputs(flow, DEFAULT_TEST_EXECUTION, Map.of("d", path)))
            .isInstanceOf(InputOutputValidationException.class)
            .hasMessageContaining("The file '" + path + "'")
            .hasMessageNotContaining(Path.of("").toAbsolutePath().toString());
    }

    private static Stream<Input<?>> inputsThatDoNotAcceptFileUploads() {
        return Stream.of(
            IonInput.builder().id("upload").type(Type.ION).build(),
            YamlInput.builder().id("upload").type(Type.YAML).build(),
            StringInput.builder().id("upload").type(Type.STRING).build(),
            SelectInput.builder().id("upload").type(Type.SELECT).build(),
            EmailInput.builder().id("upload").type(Type.EMAIL).build(),
            SecretInput.builder().id("upload").type(Type.SECRET).build(),
            URIInput.builder().id("upload").type(Type.URI).build()
        );
    }

    @ParameterizedTest
    @MethodSource("inputsThatDoNotAcceptFileUploads")
    void shouldRejectFileUploadForEveryInputTypeOtherThanFile(Input<?> input) {
        // Given
        Publisher<CompletedPart> data = Mono.just(memoryCompletedFileUpload("upload", "data.txt", "content".getBytes(StandardCharsets.UTF_8)));

        // When
        List<InputAndValue> values = flowInputOutput.validateExecutionInputs(List.of(input), null, DEFAULT_TEST_EXECUTION, data).block();

        // Then
        assertThat(values).hasSize(1);
        assertThat(values.getFirst().exceptions())
            .as("a file upload for a %s input must be rejected", input.getType())
            .isNotEmpty();
        // the raw value must stay a plain String (the storage URI), never leak the internal upload marker
        assertThat(values.getFirst().value()).isInstanceOf(String.class);
    }

    @Test
    void shouldIgnoreFileUploadOnDisabledInputInsteadOfRejectingIt() {
        // Given
        StringInput trigger = StringInput.builder().id("trigger").build();
        // disabled: dependsOn condition never matches
        IonInput disabledPayload = IonInput.builder()
            .id("payload")
            .type(Type.ION)
            .dependsOn(new DependsOn(List.of("trigger"), "{{ inputs.trigger equals 'enable-payload' }}"))
            .build();
        Publisher<CompletedPart> data = Flux.concat(
            Mono.just(memoryCompletedPart("trigger", "something-else".getBytes(StandardCharsets.UTF_8))),
            Mono.just(memoryCompletedFileUpload("payload", "data.ion", "{a:1}".getBytes(StandardCharsets.UTF_8)))
        );

        // When
        List<InputAndValue> values = flowInputOutput.validateExecutionInputs(List.of(trigger, disabledPayload), null, DEFAULT_TEST_EXECUTION, data).block();

        // Then: a disabled input is dropped like any other disabled input, not rejected for its stray file upload
        InputAndValue payloadResult = values.stream().filter(it -> it.input().getId().equals("payload")).findFirst().orElseThrow();
        assertThat(payloadResult.enabled()).isFalse();
        assertThat(payloadResult.exceptions()).isNull();
    }

    @Test
    void shouldStillAcceptFileUploadOnFileInputAlongsideOtherInputs() {
        // Given
        Flow flow = Flow.builder()
            .id("test-flow")
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.test")
            .inputs(
                List.of(
                    FileInput.builder().id("upload").type(Type.FILE).build(),
                    StringInput.builder().id("comment").type(Type.STRING).build()
                )
            )
            .build();

        // When
        Map<String, Object> result = flowInputOutput.readExecutionInputs(
            flow,
            IdUtils.create(),
            Flux.concat(
                Mono.just(memoryCompletedFileUpload("upload", "data.csv", "col1,col2".getBytes(StandardCharsets.UTF_8))),
                Mono.just(memoryCompletedPart("comment", "hello".getBytes(StandardCharsets.UTF_8)))
            )
        ).block();

        // Then
        assertThat(result.get("upload")).isInstanceOf(URI.class);
        assertThat(result.get("comment")).isEqualTo("hello");
    }

    @Test
    void shouldNotFailWhenFlowHasNoDeclaredInputsAndAFileIsUploaded() {
        // Given
        Flow flow = Flow.builder()
            .id("test-flow")
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.test")
            .inputs(null)
            .build();

        // When: an undeclared-inputs flow must not NPE while looking up the (null) declared input list
        Map<String, Object> outputs = flowInputOutput.readExecutionInputs(
            flow,
            IdUtils.create(),
            Flux.just(memoryCompletedFileUpload("upload", "data.txt", "content".getBytes(StandardCharsets.UTF_8)))
        ).block();

        // Then: the upload is stored under an undeclared input id, which is a separate (pre-existing) warning path
        assertThat(outputs).isEmpty();
    }

    @Test
    void shouldExpandFormInputsToConcreteDottedLeaves() {
        // Given a FORM grouping a STRING child
        FormInput form = FormInput.builder()
            .id("environment")
            .type(Type.FORM)
            .inputs(
                List.of(
                    StringInput.builder().id("region").type(Type.STRING).build()
                )
            )
            .build();

        // When expanded
        List<Input<?>> leaves = Input.expandToLeaves(List.of(form));

        // Then the FORM is gone and the leaf is a real StringInput carrying the dotted id (make-or-break:
        // the Jackson round-trip in copyWithId must preserve the concrete subtype, or downstream casts blow up).
        assertThat(leaves).hasSize(1);
        assertThat(leaves.getFirst()).isInstanceOf(StringInput.class);
        assertThat(leaves.getFirst().getId()).isEqualTo("environment.region");
    }

    @Test
    void shouldResolveFormGroupedInputsAsNestedMap() {
        // Given a flow whose FORM 'environment' groups 'region', plus an ungrouped top-level input
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(
                List.of(
                    FormInput.builder()
                        .id("environment")
                        .type(Type.FORM)
                        .inputs(
                            List.of(
                                StringInput.builder().id("region").type(Type.STRING).required(true).build()
                            )
                        )
                        .build(),
                    StringInput.builder().id("api_key").type(Type.STRING).required(true).build()
                )
            )
            .build();

        // When submitting dotted part names
        Map<String, Object> result = flowInputOutput.readExecutionInputs(
            flow,
            DEFAULT_TEST_EXECUTION,
            Map.of("environment.region", "EU", "api_key", "secret")
        );

        // Then the grouped input nests under the form key, the ungrouped one stays flat
        assertThat(result.get("environment")).isInstanceOf(Map.class);
        assertThat(((Map<?, ?>) result.get("environment")).get("region")).isEqualTo("EU");
        assertThat(result.get("api_key")).isEqualTo("secret");
    }

    @Test
    void shouldInjectFormChildDefaultAsNestedValue() {
        // Given a FORM child carrying a default and no submitted value
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(
                List.of(
                    FormInput.builder()
                        .id("environment")
                        .type(Type.FORM)
                        .inputs(
                            List.of(
                                StringInput.builder().id("region").type(Type.STRING).defaults(Property.ofValue("EU")).build()
                            )
                        )
                        .build()
                )
            )
            .build();

        // When submitting nothing
        Map<String, Object> result = flowInputOutput.readExecutionInputs(flow, DEFAULT_TEST_EXECUTION, Map.of());

        // Then the default lands nested under the form key
        assertThat(result.get("environment")).isInstanceOf(Map.class);
        assertThat(((Map<?, ?>) result.get("environment")).get("region")).isEqualTo("EU");
    }

    @Test
    void shouldResolveSecretFormChildAsNestedValue() throws GeneralSecurityException {
        // Given a SECRET child inside a FORM, resolved from a secret() expression default
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(
                List.of(
                    FormInput.builder()
                        .id("credentials")
                        .type(Type.FORM)
                        .inputs(
                            List.of(
                                SecretInput.builder()
                                    .id("api_key")
                                    .type(Type.SECRET)
                                    .defaults(Property.ofExpression("{{ secret('???') }}"))
                                    .required(false)
                                    .build()
                            )
                        )
                        .build()
                )
            )
            .build();

        // When reading inputs (read path does not obfuscate)
        Map<String, Object> result = flowInputOutput.readExecutionInputs(flow, DEFAULT_TEST_EXECUTION, Map.of());

        // Then the SECRET child survives expansion as a concrete SecretInput and resolves nested,
        // encrypted (proving the SECRET type was preserved through the dotted-leaf round-trip).
        assertThat(result.get("credentials")).isInstanceOf(Map.class);
        Object apiKey = ((Map<?, ?>) result.get("credentials")).get("api_key");
        assertThat(apiKey).isInstanceOf(EncryptedString.class);
        assertThat(EncryptionService.decrypt(secretKey, ((EncryptedString) apiKey).getValue())).isEqualTo(TEST_SECRET_VALUE);
    }

    @Test
    void shouldEncryptSubmittedFormNestedSecret() throws GeneralSecurityException {
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(
                List.of(
                    FormInput.builder()
                        .id("credentials")
                        .type(Type.FORM)
                        .inputs(
                            List.of(
                                SecretInput.builder()
                                    .id("api_key")
                                    .type(Type.SECRET)
                                    .required(true)
                                    .build()
                            )
                        )
                        .build()
                )
            )
            .build();

        Map<String, Object> result = flowInputOutput.readExecutionInputs(
            flow, DEFAULT_TEST_EXECUTION, Map.of("credentials.api_key", "my-plaintext-secret")
        );

        Object apiKey = ((Map<?, ?>) result.get("credentials")).get("api_key");
        assertThat(apiKey).isInstanceOf(EncryptedString.class);
        assertThat(EncryptionService.decrypt(secretKey, ((EncryptedString) apiKey).getValue()))
            .isEqualTo("my-plaintext-secret");
    }

    @Test
    void shouldIncludeBothFormAndReusableRefSecretIdsInResolvableInputs() {
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(
                List.of(
                    FormInput.builder()
                        .id("creds")
                        .type(Type.FORM)
                        .inputs(
                            List.of(
                                SecretInput.builder().id("token").type(Type.SECRET).required(true).build()
                            )
                        )
                        .build(),
                    ReusableInputsInput.builder()
                        .id("block")
                        .type(Type.REUSABLE_INPUTS)
                        .ref("my-block")
                        .required(false)
                        .build()
                )
            )
            .build();

        // Stub expander: resolves the REUSABLE_INPUTS reference to a single SECRET child
        ReusableInputsExpander stubExpander = (tenantId, ns, input, path) -> List.of(SecretInput.builder().id(input.getId() + ".api_key").type(Type.SECRET).required(true).build());

        List<String> secretIds = flow.resolvableInputs(stubExpander).stream()
            .filter(i -> i.getType() == Type.SECRET)
            .map(Input::getId)
            .toList();

        assertThat(secretIds).containsExactlyInAnyOrder("creds.token", "block.api_key");
    }

    @Test
    void shouldResolveFormInputsAsFlatDottedLeafList() {
        // Given a flow whose FORM 'environment' groups 'region', plus an ungrouped top-level input.
        Flow flow = Flow.builder()
            .id("test-flow")
            .namespace("io.kestra.test")
            .inputs(
                List.of(
                    FormInput.builder()
                        .id("environment")
                        .type(Type.FORM)
                        .inputs(
                            List.of(
                                StringInput.builder().id("region").type(Type.STRING).required(true).build()
                            )
                        )
                        .build(),
                    StringInput.builder().id("api_key").type(Type.STRING).required(true).build()
                )
            )
            .build();

        // When resolving submitted dotted part names. resolveInputs is the synchronous core of
        // validateExecutionInputs — i.e. the /validate response the Flow Execute wizard (Part B) consumes.
        List<InputAndValue> values = flowInputOutput.resolveInputsWithPlainTextSecrets(
            flow.getInputs(), flow, DEFAULT_TEST_EXECUTION,
            Map.of("environment.region", "EU", "api_key", "secret")
        );

        // Then the contract is a FLAT list keyed by dotted leaf id: no raw FORM node, no bare child id.
        // Frontend Part B merges the /validate response by these dotted ids, so this keying is load-bearing.
        assertThat(values).extracting(v -> v.input().getId())
            .containsExactlyInAnyOrder("environment.region", "api_key");
        assertThat(values).noneMatch(v -> v.input() instanceof FormInput);
        InputAndValue region = values.stream()
            .filter(v -> v.input().getId().equals("environment.region")).findFirst().orElseThrow();
        assertThat(region.value()).isEqualTo("EU");
    }

    @Test
    void shouldResolveEmptyStringAsNullForOptionalIntInput() {
        // Given — an optional INT input receiving "" (Pebble renders a null reference as "")
        IntInput input = IntInput.builder()
            .id("integerValue")
            .type(Type.INT)
            .required(false)
            .build();

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(input), null, DEFAULT_TEST_EXECUTION, Map.of("integerValue", "")
        );

        // Then — resolves to null without throwing
        assertThat(values).hasSize(1);
        assertThat(values.getFirst().value()).isNull();
        assertThat(values.getFirst().exceptions()).isNull();
    }

    @Test
    void shouldApplyDefaultWhenOptionalIntInputIsEmptyString() {
        // Given — an optional INT input with a default, receiving "" from a Pebble expression
        IntInput input = IntInput.builder()
            .id("integerValue")
            .type(Type.INT)
            .required(false)
            .defaults(Property.ofValue(42))
            .build();

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(input), null, DEFAULT_TEST_EXECUTION, Map.of("integerValue", "")
        );

        // Then — the declared default is applied instead of throwing
        assertThat(values).hasSize(1);
        assertThat(values.getFirst().value()).isEqualTo(42);
        assertThat(values.getFirst().isDefault()).isTrue();
        assertThat(values.getFirst().exceptions()).isNull();
    }

    @Test
    void shouldFailWithMissingRequiredWhenRequiredIntInputIsEmptyString() {
        // Given — a required INT input receiving "" (regression guard: error must not say "For input string")
        IntInput input = IntInput.builder()
            .id("integerValue")
            .type(Type.INT)
            .required(true)
            .build();

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(input), null, DEFAULT_TEST_EXECUTION, Map.of("integerValue", "")
        );

        // Then — a "missing required" validation error, not a parse error
        assertThat(values).hasSize(1);
        assertThat(values.getFirst().exceptions()).isNotNull().isNotEmpty();
        assertThat(values.getFirst().exceptions().stream().map(InputOutputValidationException::getMessage).findFirst())
            .isPresent()
            .hasValueSatisfying(msg -> assertThat(msg).contains("Missing required input"));
    }

    @Test
    void shouldKeepEmptyStringForStringInput() {
        // Given — STRING is a text type; "" must remain a valid value (regression guard)
        StringInput input = StringInput.builder()
            .id("textValue")
            .type(Type.STRING)
            .required(false)
            .build();

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(input), null, DEFAULT_TEST_EXECUTION, Map.of("textValue", "")
        );

        // Then — "" is preserved as-is for text types
        assertThat(values).hasSize(1);
        assertThat(values.getFirst().value()).isEqualTo("");
        assertThat(values.getFirst().exceptions()).isNull();
    }

    @Test
    void shouldResolveEmptyStringAsNullForOptionalFloatInput() {
        // Given — FLOAT is also a non-text type; same normalization should apply
        FloatInput input = FloatInput.builder()
            .id("floatValue")
            .type(Type.FLOAT)
            .required(false)
            .build();

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(input), null, DEFAULT_TEST_EXECUTION, Map.of("floatValue", "")
        );

        // Then — resolves to null without throwing
        assertThat(values).hasSize(1);
        assertThat(values.getFirst().value()).isNull();
        assertThat(values.getFirst().exceptions()).isNull();
    }

    @Test
    void shouldKeepEmptyStringForEmailInput() {
        // Given — EMAIL is a text type; "" is allowed by EmailInput's validator pattern (which includes ^$).
        // An optional EMAIL receiving "" resolves to "" (not null), matching the existing validator design.
        EmailInput input = EmailInput.builder()
            .id("emailValue")
            .type(Type.EMAIL)
            .required(false)
            .build();

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(input), null, DEFAULT_TEST_EXECUTION, Map.of("emailValue", "")
        );

        // Then — "" is preserved for EMAIL inputs
        assertThat(values).hasSize(1);
        assertThat(values.getFirst().value()).isEqualTo("");
        assertThat(values.getFirst().exceptions()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = { "yes", "1", "maybe", "xyz" })
    void shouldRejectInvalidBooleanInput(String value) {
        // Given
        BoolInput input = BoolInput.builder()
            .id("active")
            .type(Type.BOOL)
            .required(true)
            .build();

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(input),
            null,
            DEFAULT_TEST_EXECUTION,
            Map.of("active", value)
        );

        // Then
        assertThat(values).hasSize(1);
        assertThat(values.getFirst().exceptions())
            .as("an invalid BOOL value must produce a validation error")
            .isNotNull()
            .isNotEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = { "true", "false", "TRUE", "False" })
    void shouldAcceptValidBooleanStringInput(String value) {
        // Given
        BoolInput input = BoolInput.builder()
            .id("active")
            .type(Type.BOOL)
            .required(true)
            .build();

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(input),
            null,
            DEFAULT_TEST_EXECUTION,
            Map.of("active", value)
        );

        // Then
        assertThat(values).hasSize(1);
        assertThat(values.getFirst().exceptions()).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void shouldAcceptBooleanInput(boolean value) {
        // Given
        BoolInput input = BoolInput.builder()
            .id("active")
            .type(Type.BOOL)
            .required(true)
            .build();

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(input),
            null,
            DEFAULT_TEST_EXECUTION,
            Map.of("active", value)
        );

        // Then
        assertThat(values).hasSize(1);
        assertThat(values.getFirst().exceptions()).isNull();
    }

    static Stream<Arguments> multiselectItemTypes() {
        return Stream.of(
            Arguments.of(Type.INT, List.of("1", "2", "3"), "[\"1\",\"2\"]", List.of(1, 2)),
            Arguments.of(Type.FLOAT, List.of("1.5", "2.5"), "[\"1.5\"]", List.of(1.5F)),
            Arguments.of(Type.BOOL, List.of("true", "false"), "[\"true\"]", List.of(true)),
            // the allowed values are compared once converted, not by their spelling
            Arguments.of(Type.FLOAT, List.of("1.50", "2.5"), "[\"1.5\"]", List.of(1.5F)),
            Arguments.of(Type.BOOL, List.of("True", "False"), "[\"true\"]", List.of(true))
        );
    }

    @ParameterizedTest
    @MethodSource("multiselectItemTypes")
    void shouldAcceptMultiselectValuesOfNonStringItemType(Type itemType, List<String> allowed, String submitted, List<?> expected) {
        // Given
        MultiselectInput input = MultiselectInput.builder()
            .id("items")
            .type(Type.MULTISELECT)
            .itemType(itemType)
            .values(allowed.stream().map(ValueOption::from).toList())
            .build();

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(input), null, DEFAULT_TEST_EXECUTION, Map.of("items", submitted)
        );

        // Then
        assertThat(values).hasSize(1);
        assertThat(values.getFirst().exceptions()).isNull();
        assertThat(values.getFirst().value()).isEqualTo(expected);
    }

    @Test
    void shouldRejectMultiselectValueOfNonStringItemTypeNotInValues() {
        // Given
        MultiselectInput input = MultiselectInput.builder()
            .id("items")
            .type(Type.MULTISELECT)
            .itemType(Type.INT)
            .values(Stream.of("1", "2", "3").map(ValueOption::from).toList())
            .build();

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(input), null, DEFAULT_TEST_EXECUTION, Map.of("items", "[\"9\"]")
        );

        // Then
        assertThat(values).hasSize(1);
        assertThat(values.getFirst().exceptions()).isNotNull().isNotEmpty();
        assertThat(values.getFirst().exceptions().stream().map(InputOutputValidationException::getMessage))
            .anySatisfy(msg -> assertThat(msg).contains("value `9` doesn't match the values `[1, 2, 3]`"));
    }

    @Test
    void shouldApplyDefaultsOfMultiselectWithNonStringItemType() {
        // Given
        MultiselectInput withDefaults = MultiselectInput.builder()
            .id("withDefaults")
            .type(Type.MULTISELECT)
            .itemType(Type.INT)
            .values(Stream.of("1", "2", "3").map(ValueOption::from).toList())
            .defaults(Property.ofValue(List.of("2", "3")))
            .build();
        MultiselectInput autoSelectFirst = MultiselectInput.builder()
            .id("autoSelectFirst")
            .type(Type.MULTISELECT)
            .itemType(Type.INT)
            .values(Stream.of("1", "2", "3").map(ValueOption::from).toList())
            .autoSelectFirst(true)
            .build();

        // When
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(withDefaults, autoSelectFirst), null, DEFAULT_TEST_EXECUTION, Map.of()
        );

        // Then
        assertThat(values).hasSize(2);
        assertThat(values).allSatisfy(value -> assertThat(value.exceptions()).isNull());
        assertThat(values.get(0).value()).isEqualTo(List.of(2, 3));
        assertThat(values.get(1).value()).isEqualTo(List.of(1));
    }

    private static List<Input<?>> diskFields() {
        return List.of(
            IntInput.builder().id("size_gb").type(Type.INT).min(10).max(2048).build(),
            StringInput.builder().id("mountpoint").type(Type.STRING).validator("^/.*").required(false).build()
        );
    }

    private static TableInput disksInput(Integer minRows, Integer maxRows) {
        return TableInput.builder().id("disks").type(Type.TABLE).columns(diskFields()).minRows(minRows).maxRows(maxRows).build();
    }

    private static Flow flowWith(Input<?>... inputs) {
        return Flow.builder().id("test-flow").namespace("io.kestra.test").inputs(List.of(inputs)).build();
    }

    @Test
    void shouldParseTableRowsFromJsonString() {
        Map<String, Object> result = flowInputOutput.readExecutionInputs(
            flowWith(disksInput(null, null)),
            DEFAULT_TEST_EXECUTION,
            Map.of("disks", "[{\"size_gb\": \"20\", \"mountpoint\": \"/data\"}, {\"size_gb\": 30, \"mountpoint\": \"/logs\"}]")
        );

        assertThat(result.get("disks")).isEqualTo(
            List.of(
                Map.of("size_gb", 20, "mountpoint", "/data"),
                Map.of("size_gb", 30, "mountpoint", "/logs")
            )
        );
    }

    @Test
    void shouldReportEveryInvalidTableCellWithItsRow() {
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(disksInput(null, null)),
            null,
            DEFAULT_TEST_EXECUTION,
            Map.of("disks", "[{\"size_gb\": 20, \"mountpoint\": \"/data\"}, {\"size_gb\": 4096, \"mountpoint\": \"var/log\"}, 3]")
        );

        assertThat(values.getFirst().exceptions())
            .extracting(Throwable::getMessage)
            .containsExactlyInAnyOrder(
                "Invalid value for input `disks`. Cause: row 2, column `size_gb`: it must be at most `2048`, but received `4096`",
                "Invalid value for input `disks`. Cause: row 2, column `mountpoint`: it must match the pattern `^/.*`",
                "Invalid value for input `disks`. Cause: row 3: expected an object"
            );
        assertThat(values.getFirst().exceptions())
            .extracting(InputOutputValidationException::getPath, InputOutputValidationException::getDetail)
            .contains(tuple("disks[1].size_gb", "it must be at most `2048`, but received `4096`"), tuple("disks[2]", "expected an object"));
    }

    @Test
    void shouldValidateEveryColumnOfEveryRow() {
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(disksInput(null, null)),
            null,
            DEFAULT_TEST_EXECUTION,
            Map.of("disks", """
                [
                  {"size_gb": 5, "mountpoint": "data"},
                  {"size_gb": 20, "mountpoint": "/ok"},
                  {"size_gb": "big", "mountpoint": "var/log"},
                  {"mountpoint": "/x"}
                ]""")
        );

        assertThat(values.getFirst().exceptions())
            .extracting(Throwable::getMessage)
            .containsExactlyInAnyOrder(
                "Invalid value for input `disks`. Cause: row 1, column `size_gb`: it must be at least `10`, but received `5`",
                "Invalid value for input `disks`. Cause: row 1, column `mountpoint`: it must match the pattern `^/.*`",
                "Invalid value for input `disks`. Cause: row 3, column `size_gb`: Cannot convert value 'big' to Integer",
                "Invalid value for input `disks`. Cause: row 3, column `mountpoint`: it must match the pattern `^/.*`",
                "Invalid value for input `disks`. Cause: row 4, column `size_gb`: missing required value"
            );
    }

    @Test
    void shouldRejectTableRowWithUndeclaredColumn() {
        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.of(disksInput(null, null)),
            null,
            DEFAULT_TEST_EXECUTION,
            Map.of("disks", "[{\"size_gb\": 20, \"mountpoint\": \"/data\", \"extra\": true}]")
        );

        assertThat(values.getFirst().exceptions())
            .extracting(Throwable::getMessage)
            .containsExactly("Invalid value for input `disks`. Cause: row 1, column `extra`: it is not declared");
    }

    @Test
    void shouldRejectTableValueThatIsNotAList() {
        for (String value : List.of("{\"size_gb\": 20}", "not json")) {
            List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
                List.of(disksInput(null, null)), null, DEFAULT_TEST_EXECUTION, Map.of("disks", value)
            );

            assertThat(values.getFirst().exceptions()).as(value).hasSize(1);
        }
    }

    @Test
    void shouldEnforceTableRowBounds() {
        TableInput input = disksInput(1, 2);

        List<InputAndValue> tooMany = flowInputOutput.resolveInputsMasked(
            List.of(input), null, DEFAULT_TEST_EXECUTION,
            Map.of("disks", "[{\"size_gb\": 20}, {\"size_gb\": 20}, {\"size_gb\": 20}]")
        );
        List<InputAndValue> tooFew = flowInputOutput.resolveInputsMasked(
            List.of(input), null, DEFAULT_TEST_EXECUTION,
            Map.of("disks", "[]")
        );

        assertThat(tooMany.getFirst().exceptions()).extracting(Throwable::getMessage)
            .containsExactly("Invalid value for input `disks`. Cause: it must have at most `2` rows");
        assertThat(tooFew.getFirst().exceptions()).extracting(Throwable::getMessage)
            .containsExactly("Invalid value for input `disks`. Cause: it must have at least `1` rows");
    }

    @Test
    void shouldSeedTableRowsFromDefaults() {
        TableInput input = TableInput.builder()
            .id("disks")
            .type(Type.TABLE)
            .columns(diskFields())
            .defaults(Property.ofValue(List.of(Map.of("size_gb", 10, "mountpoint", "/"))))
            .build();

        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(List.of(input), null, DEFAULT_TEST_EXECUTION, Map.of());

        assertThat(values.getFirst().exceptions()).isNull();
        assertThat(values.getFirst().isDefault()).isTrue();
        assertThat(values.getFirst().value()).isEqualTo(List.of(Map.of("size_gb", 10, "mountpoint", "/")));
    }

    private static TableInput componentsFilteredBy(TableFilter.Operation operation, Object value) {
        return componentsFilteredByBuilder(operation, value).build();
    }

    private static TableInput.TableInputBuilder<?, ?> componentsFilteredByBuilder(TableFilter.Operation operation, Object value) {
        return TableInput.builder()
            .id("components")
            .type(Type.TABLE)
            .columns(
                List.of(
                    StringInput.builder().id("type").type(Type.STRING).build(),
                    StringInput.builder().id("name").type(Type.STRING).build()
                )
            )
            .defaults(
                Property.ofValue(
                    List.of(
                        Map.of("type", "linux", "name", "web"),
                        Map.of("type", "windows", "name", "ad"),
                        Map.of("type", "linux", "name", "db")
                    )
                )
            )
            .dependsOn(new DependsOn(List.of("component_types"), null))
            .filters(List.of(new TableFilter("type", operation, value)));
    }

    @Test
    void shouldKeepOnlyTheDefaultRowsMatchingFiltersRenderedFromTheInputsTheyDependOn() {
        MultiselectInput types = MultiselectInput.builder().id("component_types").type(Type.MULTISELECT).values(List.of(ValueOption.from("linux"), ValueOption.from("windows"))).build();
        TableInput components = componentsFilteredBy(TableFilter.Operation.IN, "{{ inputs.component_types }}");

        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(List.<Input<?>> of(types, components), null, DEFAULT_TEST_EXECUTION, Map.of("component_types", List.of("linux")));

        InputAndValue table = values.get(1);
        assertThat(table.exceptions()).isNull();
        assertThat(table.value()).isEqualTo(List.of(Map.of("type", "linux", "name", "web"), Map.of("type", "linux", "name", "db")));
        assertThat(((TableInput) table.input()).getFilters().getFirst().value()).isEqualTo(List.of("linux"));
        assertThat(((TableInput) table.input()).getMatchingDefaults()).containsExactly(0, 2);
    }

    private List<InputAndValue> submitComponents(TableInput components, String rows) {
        MultiselectInput types = MultiselectInput.builder().id("component_types").type(Type.MULTISELECT).values(List.of(ValueOption.from("linux"), ValueOption.from("windows"))).build();
        return flowInputOutput.resolveInputsMasked(
            List.<Input<?>> of(types, components),
            null,
            DEFAULT_TEST_EXECUTION,
            Map.of("component_types", List.of("linux"), "components", rows)
        );
    }

    @Test
    void shouldAcceptSubmittedRowsMatchingTheFilters() {
        TableInput components = componentsFilteredBy(TableFilter.Operation.IN, "{{ inputs.component_types }}");

        InputAndValue table = submitComponents(components, "[{\"type\": \"linux\", \"name\": \"db\"}]").get(1);

        assertThat(table.exceptions()).isNull();
        assertThat(table.value()).isEqualTo(List.of(Map.of("type", "linux", "name", "db")));
    }

    @Test
    void shouldRefuseASubmittedRowNotMatchingTheFilters() {
        TableInput components = componentsFilteredBy(TableFilter.Operation.IN, "{{ inputs.component_types }}");

        InputAndValue table = submitComponents(components, "[{\"type\": \"linux\", \"name\": \"web\"}, {\"type\": \"windows\", \"name\": \"ad\"}]").get(1);

        assertThat(table.exceptions()).singleElement().satisfies(exception ->
        {
            assertThat(exception.getMessage()).contains("row 2, column `type`: it doesn't match the filter `IN [linux]`");
            assertThat(exception.getPath()).isEqualTo("components[1].type");
            assertThat(exception.getDetail()).isEqualTo("it doesn't match the filter `IN [linux]`");
        });
    }

    @Test
    void shouldRefuseMoreSubmittedRowsThanTheMatchingDefaultsWithoutRowDuplication() {
        TableInput components = componentsFilteredBy(TableFilter.Operation.IN, "{{ inputs.component_types }}");

        InputAndValue table = submitComponents(components, "[{\"type\": \"linux\", \"name\": \"web\"}, {\"type\": \"linux\", \"name\": \"web\"}, {\"type\": \"linux\", \"name\": \"db\"}]")
            .get(1);

        assertThat(table.exceptions()).extracting(InputOutputValidationException::getMessage).singleElement().asString()
            .contains("it must have at most `2` rows");
    }

    @Test
    void shouldAcceptADuplicatedRowWhenRowDuplicationIsAllowed() {
        TableInput components = componentsFilteredByBuilder(TableFilter.Operation.IN, "{{ inputs.component_types }}").allowRowDuplication(true).build();

        InputAndValue table = submitComponents(components, "[{\"type\": \"linux\", \"name\": \"web\"}, {\"type\": \"linux\", \"name\": \"web\"}, {\"type\": \"linux\", \"name\": \"db\"}]")
            .get(1);

        assertThat(table.exceptions()).isNull();
        assertThat((List<?>) table.value()).hasSize(3);
    }

    @Test
    void shouldCheckASelectColumnAgainstTheValuesOfItsExpression() {
        MultiselectInput types = MultiselectInput.builder().id("component_types").type(Type.MULTISELECT).values(List.of(ValueOption.from("linux"), ValueOption.from("windows"))).build();
        TableInput components = TableInput.builder()
            .id("components")
            .type(Type.TABLE)
            .dependsOn(new DependsOn(List.of("component_types"), null))
            .columns(List.of(SelectInput.builder().id("type").type(Type.SELECT).expression("{{ inputs.component_types }}").build()))
            .build();

        List<InputAndValue> values = flowInputOutput.resolveInputsMasked(
            List.<Input<?>> of(types, components),
            null,
            DEFAULT_TEST_EXECUTION,
            Map.of("component_types", List.of("linux"), "components", "[{\"type\": \"linux\"}, {\"type\": \"windows\"}]")
        );

        InputAndValue table = values.get(1);
        assertThat(((SelectInput) ((TableInput) table.input()).getColumns().getFirst()).getValues()).extracting(ValueOption::value).containsExactly("linux");
        assertThat(table.exceptions()).extracting(InputOutputValidationException::getMessage).singleElement().asString()
            .contains("row 2, column `type`");
    }

    @Test
    void shouldResolveTableNestedInFormAsNestedList() {
        Flow flow = flowWith(
            FormInput.builder().id("env").type(Type.FORM).inputs(List.of(disksInput(null, null))).build()
        );

        Map<String, Object> result = flowInputOutput.readExecutionInputs(
            flow,
            DEFAULT_TEST_EXECUTION,
            Map.of("env.disks", "[{\"size_gb\": 20, \"mountpoint\": \"/data\"}]")
        );

        assertThat(((Map<?, ?>) result.get("env")).get("disks")).isEqualTo(List.of(Map.of("size_gb", 20, "mountpoint", "/data")));
    }

    private static CompletedPart memoryCompletedPart(String name, byte[] content) {
        return CompletedAttribute.create(
            new FormFieldMetadata(name, null, null),
            ReadBufferFactory.getJdkFactory().adapt(content)
        );
    }

    private static CompletedFileUpload memoryCompletedFileUpload(String name, String fileName, byte[] content) {
        return CompletedFileUpload.ofMemory(
            new FormFieldMetadata(name, fileName, null),
            ReadBufferFactory.getJdkFactory().adapt(content)
        );
    }
}
