package io.kestra.core.models.dashboards;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonIgnore;

import io.kestra.core.models.HasUID;
import io.kestra.core.models.SoftDeletable;
import io.kestra.core.models.dashboards.charts.Chart;
import io.kestra.core.serializers.YamlParser;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.validations.DashboardQueryTimeoutValidation;
import io.kestra.core.validations.DashboardValidation;
import io.kestra.core.validations.TenantId;

import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

@SuperBuilder(toBuilder = true)
@Getter
@NoArgsConstructor
@ToString
@DashboardValidation
public class Dashboard implements HasUID, SoftDeletable<Dashboard> {
    // Reserved sentinel id resolving to the built-in default dashboard; not a real stored dashboard, never shown in autocompletion
    public static final String DEFAULT_DASHBOARD_ID = "_default";
    private static final String DEFAULT_MAIN_DEFINITION_RESOURCE = "dashboards/default_main_definition.yaml";

    @Hidden
    @TenantId
    private String tenantId;

    @Schema(title = "Identifier of the dashboard.")
    @NotNull
    @NotBlank
    private String id;

    @Schema(title = "Title shown at the top of the dashboard.")
    @NotNull
    @NotBlank
    private String title;

    @Schema(title = "Description of the dashboard.")
    private String description;

    @Schema(title = "Time range the charts show when the dashboard opens, and its upper bound.")
    @Valid
    @Builder.Default
    private TimeWindow timeWindow = TimeWindow.builder().build();

    /** Overrides {@code kestra.dashboards.query-timeout} for this dashboard's charts, up to the configured maximum. */
    @Schema(title = "Longest time a chart's query may run on this dashboard.", description = "Overrides `kestra.dashboards.query-timeout`, up to the configured maximum.")
    @DashboardQueryTimeoutValidation
    private Duration queryTimeout;

    @Schema(title = "Charts of the dashboard, laid out in order on a 12-column grid.")
    @Valid
    private List<Chart<?>> charts;

    @Hidden
    @NotNull
    @Builder.Default
    private boolean deleted = false;

    @Hidden
    private Instant created;

    @Hidden
    private Instant updated;

    @Hidden
    private String sourceCode;

    @Nullable
    @Schema(title = "SHA-256 of the source, as saved.", description = "Set on every save. Null for dashboards saved before the hash was kept.", accessMode = Schema.AccessMode.READ_ONLY)
    private String hash;

    @Override
    @JsonIgnore
    public String uid() {
        return IdUtils.fromParts(
            tenantId,
            id
        );
    }

    @Override
    public Dashboard toDeleted() {
        return this.toBuilder()
            .deleted(true)
            .build();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (o == null || getClass() != o.getClass())
            return false;
        Dashboard dashboard = (Dashboard) o;
        return deleted == dashboard.deleted && Objects.equals(tenantId, dashboard.tenantId) && Objects.equals(id, dashboard.id) && Objects.equals(title, dashboard.title)
            && Objects.equals(description, dashboard.description) && Objects.equals(timeWindow, dashboard.timeWindow) && Objects.equals(charts, dashboard.charts)
            && Objects.equals(sourceCode, dashboard.sourceCode);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, id, title, description, timeWindow, charts, deleted, sourceCode);
    }

    public static Dashboard defaultDashboard(String tenantId) {
        String yaml = readClasspathResource(DEFAULT_MAIN_DEFINITION_RESOURCE);

        return YamlParser.parse(yaml, Dashboard.class).toBuilder()
            .id(DEFAULT_DASHBOARD_ID)
            .tenantId(tenantId)
            .sourceCode("id: " + DEFAULT_DASHBOARD_ID + "\n" + yaml)
            .deleted(false)
            .build();
    }

    public static String readClasspathResource(String path) {
        try (var is = Dashboard.class.getClassLoader().getResourceAsStream(path)) {
            if (is == null) {
                throw new IllegalStateException("Missing resource: " + path);
            }
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
