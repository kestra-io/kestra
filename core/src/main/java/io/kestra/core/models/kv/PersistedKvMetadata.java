package io.kestra.core.models.kv;

import java.time.Instant;
import java.util.Optional;

import com.fasterxml.jackson.annotation.JsonProperty;

import io.kestra.core.models.HasUID;
import io.kestra.core.models.SoftDeletable;
import io.kestra.core.models.TenantInterface;
import io.kestra.core.storages.kv.KVEntry;
import io.kestra.core.storages.kv.KVStore;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.validations.TenantId;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;

@Builder(toBuilder = true)
@Slf4j
@Getter
@FieldDefaults(makeFinal = true, level = AccessLevel.PRIVATE)
@ToString
@EqualsAndHashCode
public class PersistedKvMetadata implements SoftDeletable<PersistedKvMetadata>, TenantInterface, HasUID {
    @With
    @Hidden
    @TenantId
    private String tenantId;

    @NotNull
    private String namespace;

    @NotNull
    private String name;

    private String description;

    // Field renamed to 'revision' but the persisted JSON key stays "version" (frozen via @JsonProperty)
    // to avoid a JSONB backfill on existing installs; see VersionJsonKeyFreezeTest.
    @NotNull
    @JsonProperty("version")
    private Integer revision;

    @Builder.Default
    private boolean last = true;

    @Nullable
    private Instant expirationDate;

    @Nullable
    private Instant created;

    @Nullable
    private Instant updated;

    private boolean deleted;

    @Nullable
    private String valueFile;

    public PersistedKvMetadata(String tenantId, String namespace, String name, String description, @JsonProperty("version") Integer revision, boolean last, @Nullable Instant expirationDate,
        @Nullable Instant created,
        @Nullable Instant updated, boolean deleted, @Nullable String valueFile) {
        this.tenantId = tenantId;
        this.namespace = namespace;
        this.name = name;
        this.description = description;
        this.revision = revision;
        this.last = last;
        this.expirationDate = expirationDate;
        this.created = Optional.ofNullable(created).orElse(Instant.now());
        this.updated = updated;
        this.deleted = deleted;
        this.valueFile = valueFile;
    }

    public static PersistedKvMetadata from(String tenantId, KVEntry kvEntry) {
        return PersistedKvMetadata.builder()
            .tenantId(tenantId)
            .namespace(kvEntry.namespace())
            .name(kvEntry.key())
            .revision(kvEntry.revision())
            .description(kvEntry.description())
            .created(kvEntry.creationDate())
            .updated(kvEntry.updateDate())
            .expirationDate(kvEntry.expirationDate())
            .valueFile(kvEntry.valueFile())
            .build();
    }

    /**
     * The storage file holding this revision's value; rows written before value files existed use the legacy name derived from the revision.
     */
    public String valueFileName() {
        return Optional.ofNullable(valueFile).orElseGet(() -> KVStore.kvFileName(name, revision));
    }

    public PersistedKvMetadata asLast() {
        return this.toBuilder().updated(Instant.now()).last(true).build();
    }

    public PersistedKvMetadata asLastAfter(int highestRevision) {
        return this.asLast().toBuilder().revision(highestRevision + 1).build();
    }

    @Override
    public PersistedKvMetadata toDeleted() {
        return this.toBuilder().updated(Instant.now()).deleted(true).build();
    }

    @Override
    public String uid() {
        return IdUtils.fromParts(getTenantId(), getNamespace(), getName(), String.valueOf(getRevision()));
    }
}
