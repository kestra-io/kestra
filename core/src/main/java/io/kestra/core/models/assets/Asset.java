package io.kestra.core.models.assets;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

import org.apache.commons.lang3.ObjectUtils;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.kestra.core.models.FieldCondition;
import io.kestra.core.models.HasUID;
import io.kestra.core.models.Label;
import io.kestra.core.models.Plugin;
import io.kestra.core.models.SoftDeletable;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.flows.FlowAction;
import io.kestra.core.models.namespaces.NamespaceInterface;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.MapUtils;
import io.kestra.core.validations.TenantId;

import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor
public abstract class Asset implements HasUID, SoftDeletable<Asset>, Plugin {
    /**
     * Metadata keys Kestra owns, under the prefix already reserved for system labels. Flat: the
     * repositories address {@link #metadata} one level deep.
     */
    public static final String SYSTEM_METADATA_PREFIX = Label.SYSTEM_PREFIX;

    public static final String STATUS_METADATA_KEY = SYSTEM_METADATA_PREFIX + "status";

    public static final String TTL_METADATA_KEY = SYSTEM_METADATA_PREFIX + "ttl";

    public static final String OWNER_METADATA_KEY = SYSTEM_METADATA_PREFIX + "owner";
    private static final Set<String> DECLARABLE_SYSTEM_KEYS = Set.of(STATUS_METADATA_KEY, TTL_METADATA_KEY, OWNER_METADATA_KEY);

    /** The platform and the tools that wrote the asset. A write adds to the stored list. */
    public static final String TOOLS_METADATA_KEY = SYSTEM_METADATA_PREFIX + "tools";

    /** The execution of the governed provisioning task that last changed the asset, shown with it. */
    public static final String LAST_EXECUTION_METADATA_KEY = SYSTEM_METADATA_PREFIX + "lastExecution";

    /** The network addresses of the asset, written by the tool that owns it as its full list. */
    public static final String ADDRESSES_METADATA_KEY = SYSTEM_METADATA_PREFIX + "addresses";

    /** The DNS names consumers reached the asset through, written by the server only. */
    public static final String LEARNED_ADDRESSES_METADATA_KEY = SYSTEM_METADATA_PREFIX + "learnedAddresses";

    /** On a retired asset, the id of the managed asset that took its place. */
    public static final String MANAGED_AS_METADATA_KEY = SYSTEM_METADATA_PREFIX + "managedAs";

    /** Metadata keys a write always replaces rather than merges, since each holds one writer's full list. */
    private static final Set<String> REPLACED_METADATA_KEYS = Set.of(ADDRESSES_METADATA_KEY, LEARNED_ADDRESSES_METADATA_KEY);

    public static final Set<String> CONDITION_FIELDS = Set.of("namespace", "id", "type", "displayName", "description", "status", "ttl", "owner");

    public static final String METADATA_PREFIX = "metadata.";

    /** The expiry buckets compare TTLs as text, so UTC ISO-8601 with millis is a contract, not a preference. */
    public static final String TTL_FORMAT = "(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z)?";

    public static final String ID_PATTERN = "^[a-zA-Z0-9][a-zA-Z0-9._:-]*";

    private static final String FULL_ID_PATTERN = "^[a-zA-Z0-9/][a-zA-Z0-9._:/-]*";

    /** The audit log detail id embeds the asset id, so the asset id has to stay this short. */
    public static final int ID_MAX_LENGTH = 150;

    /** The id an asset was given, when {@link #normalizeId(String)} changed it. */
    public static final String FULL_ID_METADATA_KEY = SYSTEM_METADATA_PREFIX + "fullId";

    @Hidden
    @TenantId
    protected String tenantId;

    @Pattern(regexp = NamespaceInterface.ID_PATTERN)
    @Size(min = 1, max = 150)
    protected String namespace;

    @NotBlank
    @Pattern(regexp = ID_PATTERN)
    @Size(min = 1, max = ID_MAX_LENGTH)
    protected String id;

    @NotBlank
    protected String type;

    @PluginProperty(dynamic = true)
    @Schema(title = "The name shown for this asset in the UI.")
    protected String displayName;

    @PluginProperty(dynamic = true)
    @Schema(title = "A description of this asset.")
    protected String description;

    @PluginProperty(dynamic = true)
    @Schema(title = "Free-form metadata attached to this asset.")
    protected Map<String, Object> metadata;


    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Size(max = 100)
    @PluginProperty(dynamic = true)
    @Schema(
        title = "The day-2 actions offered on this asset, each backing onto a flow.",
        description = "Assets and flows are decoupled, and actions edited from the UI or the API are not written back to the flow. " +
            "When `assetActions` is declared in a flow, the actions stored on the asset are replaced by the declared ones on each execution, and edits made from the UI or the API are overwritten. " +
            "When it is omitted, the stored actions are kept. " +
            "It's up to you to manage the actions of an asset either as code in the flow or from the UI and the API."
    )
    private List<@Valid FlowAction> assetActions;

    // A single parent stays an object, the only shape 2.1 readers and the assets they stored know.
    @Nullable
    @JsonFormat(with = { JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY, JsonFormat.Feature.WRITE_SINGLE_ELEM_ARRAYS_UNWRAPPED })
    @PluginProperty(dynamic = true)
    @Schema(
        title = "The assets this one is part of.",
        description = "One reference or a list of them, each an id or an object. A task adds the parents it declares to the stored ones, or leaves one with `removed: true`, and a bulk import keeps the stored ones, while an update from the UI or the API replaces them. An empty list removes them, and omitting the property keeps them.",
        implementation = Object.class,
        anyOf = { AssetRelationRef.class, AssetRelationRef[].class }
    )
    private List<@Valid AssetRelationRef> partOf;

    @Nullable
    @Size(max = 50)
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @PluginProperty(dynamic = true)
    @Schema(title = "Assets related to this one.", description = "Declaration only: turned into RELATED relations when the asset is written, and not persisted on the asset by the platform.")
    private List<@Valid AssetRelationRef> related;

    @Nullable
    @Size(max = 50)
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @Schema(
        title = "Assets this one depends on without being part of them.",
        description = "Declaration only: turned into DEPENDS_ON relations from this asset when it is written, and not persisted on the asset by the platform. For a link that does not make this asset a part of the other one, such as a database a team creates inside its own deployment on a server another team owns."
    )
    private List<@Valid AssetRelationRef> dependsOn;

    @Nullable
    @Hidden
    private Instant created;

    @Nullable
    @Hidden
    private Instant updated;

    @Hidden
    private boolean deleted;

    public Asset(
        String tenantId,
        String namespace,
        String id,
        String type,
        String displayName,
        String description,
        Map<String, Object> metadata,
        Instant created,
        Instant updated,
        boolean deleted) {
        this.tenantId = tenantId;
        this.namespace = namespace;
        this.id = normalizeId(id);
        this.type = type;
        this.displayName = displayName;
        this.description = description;
        this.metadata = Optional.ofNullable(metadata).map(HashMap::new).orElse(new HashMap<>());
        if (!Objects.equals(id, this.id)) {
            this.metadata.put(FULL_ID_METADATA_KEY, id);
        }
        Instant now = now();
        this.created = Optional.ofNullable(created).orElse(now);
        this.updated = Optional.ofNullable(updated).orElse(now);
        this.deleted = deleted;
    }

    /**
     * Merges this asset over {@code previousAsset}, which is {@code null} on creation. Metadata objects are merged
     * key by key, and the items of a metadata list are added to the stored ones.
     *
     * @param previousAsset the stored asset this one is merged over, or {@code null} when creating.
     * @param namespaceDeclared whether the source explicitly declared the namespace field (present, even as
     *        an explicit {@code null}) rather than omitting it — {@code true} lets this namespace (including
     *        {@code null}, clearing it to Global) win over the stored one; {@code false} means it was omitted,
     *        so the previous namespace is kept.
     * @return this asset, merged.
     */
    public <T extends Asset> T toUpdated(T previousAsset, boolean namespaceDeclared) {
        return toUpdated(previousAsset, namespaceDeclared, false);
    }

    /**
     * Same as {@link #toUpdated(Asset, boolean)}, with a choice on the metadata lists.
     *
     * @param replaceLists {@code true} for a metadata list, at any depth, to replace the stored one instead of adding to it.
     */
    public <T extends Asset> T toUpdated(T previousAsset, boolean namespaceDeclared, boolean replaceLists) {
        this.created = Optional.ofNullable(previousAsset).map(Asset::getCreated).or(() -> Optional.ofNullable(this.created)).orElseGet(Instant::now);
        this.updated = now();

        String previousType = Optional.ofNullable(previousAsset).map(Asset::getType).orElse(null);
        // External is a placeholder for "referenced but never declared", never a real user-chosen type: a
        // real declared type always wins over it, regardless of write order.
        this.type = (this.type != null && !External.ASSET_TYPE.equals(this.type))
            ? this.type
            : ObjectUtils.firstNonNull(previousType, this.type);

        this.namespace = namespaceDeclared
            ? this.namespace
            : Optional.ofNullable(previousAsset).map(Asset::getNamespace).orElse(this.namespace);

        this.displayName = Optional.ofNullable(this.displayName).or(() -> Optional.ofNullable(previousAsset).map(Asset::getDisplayName)).orElse(null);
        this.description = Optional.ofNullable(this.description).or(() -> Optional.ofNullable(previousAsset).map(Asset::getDescription)).orElse(null);
        Map<String, Object> incomingMetadata = MapUtils.emptyOnNull(this.metadata);
        Map<String, Object> previousMetadata = Optional.ofNullable(previousAsset).map(Asset::getMetadata).orElse(null);
        Map<String, Object> mergedMetadata = previousMetadata == null
            ? new HashMap<>(incomingMetadata)
            : MapUtils.mergeWithNullableValues(previousMetadata, incomingMetadata);
        incomingMetadata.forEach((key, value) ->
        {
            if (value == null) {
                mergedMetadata.remove(key);
            } else if (REPLACED_METADATA_KEYS.contains(key)) {
                mergedMetadata.put(key, value);
            } else if (replaceLists && previousMetadata != null) {
                mergedMetadata.put(key, mergeReplacingLists(previousMetadata.get(key), value));
            }
        });
        this.metadata = mergedMetadata;

        this.assetActions = this.assetActions != null
            ? this.assetActions
            : Optional.ofNullable(previousAsset).map(Asset::getAssetActions).orElse(null);

        List<AssetRelationRef> parents = this.partOf != null || previousAsset == null ? this.partOf : previousAsset.getPartOf();
        List<AssetRelationRef> kept = distinctParents(ListUtils.emptyOnNull(parents));
        this.partOf = kept.isEmpty() ? null : kept;

        return (T) this;
    }

    private static Object mergeReplacingLists(Object previous, Object incoming) {
        if (incoming == null) {
            return previous;
        }
        if (!(previous instanceof Map<?, ?> previousMap) || !(incoming instanceof Map<?, ?> incomingMap)) {
            return incoming;
        }
        Map<Object, Object> merged = new HashMap<>(previousMap);
        incomingMap.forEach((key, value) -> merged.put(key, mergeReplacingLists(previousMap.get(key), value)));
        return merged;
    }

    /** Of two references to the same parent, the last one wins, completed with what only the first one says; a parent removed last is left out. */
    private static List<AssetRelationRef> distinctParents(List<AssetRelationRef> parents) {
        Map<String, AssetRelationRef> byId = new LinkedHashMap<>();
        for (AssetRelationRef parent : parents) {
            if (Boolean.TRUE.equals(parent.removed())) {
                byId.remove(parent.id());
            } else {
                byId.merge(
                    parent.id(), parent, (known, declared) -> new AssetRelationRef(
                        declared.id(), ObjectUtils.getIfNull(declared.namespace(), known.namespace()), ObjectUtils.getIfNull(declared.role(), known.role()), declared.hidden(), null
                    )
                );
            }
        }
        return List.copyOf(byId.values());
    }

    /** Convenience for callers with no raw-source presence information: a non-null namespace is treated as declared. */
    public <T extends Asset> T toUpdated(T previousAsset) {
        return toUpdated(previousAsset, this.namespace != null);
    }

    @JsonProperty("status")
    @PluginProperty(dynamic = true)
    @Schema(title = "The status of this asset.")
    public String getStatus() {
        return reserved(STATUS_METADATA_KEY);
    }

    /** An empty value is meaningful: it is how "no expiry" is stored, and differs from an absent key. */
    @JsonProperty("ttl")
    @PluginProperty(dynamic = true)
    @Schema(title = "When this asset expires, as a UTC timestamp with millisecond precision (yyyy-MM-dd'T'HH:mm:ss.SSS'Z'); empty for no expiry.")
    @Pattern(regexp = TTL_FORMAT, message = "must be a UTC timestamp with millisecond precision (yyyy-MM-dd'T'HH:mm:ss.SSS'Z'), or empty for no expiry")
    public String getTtl() {
        return reserved(TTL_METADATA_KEY);
    }

    @JsonProperty("owner")
    @PluginProperty(dynamic = true)
    @Schema(title = "The owner of this asset.")
    public String getOwner() {
        return reserved(OWNER_METADATA_KEY);
    }

    public void setStatus(String status) {
        reserve(STATUS_METADATA_KEY, status);
    }

    public void setTtl(String ttl) {
        reserve(TTL_METADATA_KEY, ttl);
    }

    public void setOwner(String owner) {
        reserve(OWNER_METADATA_KEY, owner);
    }

    /** Removes the system metadata a flow cannot declare: every key under {@code system.} but those of {@code status}, {@code ttl} and {@code owner}. */
    public void removeUndeclarableMetadata() {
        if (metadata != null) {
            Object fullId = metadata.get(FULL_ID_METADATA_KEY);
            metadata.keySet().removeIf(key -> key.startsWith(SYSTEM_METADATA_PREFIX) && !DECLARABLE_SYSTEM_KEYS.contains(key));
            if (fullId != null && !fullId.toString().equals(id) && normalizeId(fullId.toString()).equals(id)) {
                metadata.put(FULL_ID_METADATA_KEY, fullId);
            }
        }
    }

    private String reserved(String key) {
        return Optional.ofNullable(metadata).map(m -> m.get(key)).map(Object::toString).orElse(null);
    }

    private void reserve(String key, String value) {
        if (value == null) {
            return;
        }
        // Bound after construction, so a subtype built through the no-args constructor has no map yet.
        if (metadata == null) {
            metadata = new HashMap<>();
        }
        metadata.put(key, value);
    }

    @Override
    public Asset toDeleted() {
        this.deleted = true;
        this.updated = now();
        return this;
    }

    @JsonAnySetter
    public void setMetadata(String name, Object value) {
        // `metadataList` is an ElasticSearch indexing-only projection of `metadata` (see EE ElasticSearchAssetRepository).
        // Fresh indices exclude it from _source, but existing/upgraded indices may still return it; never fold it back
        // into the metadata map.
        if ("metadataList".equals(name)) {
            return;
        }
        metadata.put(name, value);
    }

    @JsonProperty("partOf")
    public void setPartOf(List<AssetRelationRef> partOf) {
        List<AssetRelationRef> named = partOf == null ? null : partOf.stream().filter(parent -> parent != null && !Boolean.TRUE.equals(parent.hidden())).toList();
        // Nothing but hidden markers and null items names no parent, so it reads as an omitted field rather than as an empty list.
        this.partOf = named != null && named.isEmpty() && !partOf.isEmpty() ? null : named;
    }

    @JsonProperty("related")
    public void setRelated(List<AssetRelationRef> related) {
        this.related = refuseRemoved(related);
    }

    @JsonProperty("dependsOn")
    public void setDependsOn(List<AssetRelationRef> dependsOn) {
        this.dependsOn = refuseRemoved(dependsOn);
    }

    private static List<AssetRelationRef> refuseRemoved(List<AssetRelationRef> references) {
        if (ListUtils.emptyOnNull(references).stream().anyMatch(reference -> reference != null && Boolean.TRUE.equals(reference.removed()))) {
            throw new IllegalArgumentException("`removed` only applies to `partOf`.");
        }
        return references;
    }

    @Override
    public String uid() {
        return Asset.uid(tenantId, id);
    }

    public static String uid(String tenantId, String id) {
        return IdUtils.fromParts(tenantId, normalizeId(id));
    }

    /**
     * The id an asset is stored and looked up by. Reverse proxies refuse or decode a slash in a URL path, so slashes
     * become colons: those at either end are dropped, and a run of slashes with the colons around it becomes one
     * colon, which leaves the colons of an id without slashes alone, such as the empty fields of an ARN. An id still
     * longer than {@link #ID_MAX_LENGTH} keeps its beginning and ends with a hash of the whole id, so that it fits,
     * stays readable and is the same wherever it is computed. A normalized id is left as it is, so the function can be
     * applied to an id whatever its origin.
     */
    public static String normalizeId(String id) {
        if (id == null) {
            return null;
        }
        String converted = id.contains("/") ? id.replaceAll("^/+|/+$", "").replaceAll(":?/+:?", ":") : id;
        if (converted.length() <= ID_MAX_LENGTH) {
            return converted;
        }
        String hash = IdUtils.from(converted);
        int end = ID_MAX_LENGTH - hash.length() - 1;
        if (Character.isHighSurrogate(converted.charAt(end - 1))) {
            end--;
        }
        return converted.substring(0, end) + ":" + hash;
    }

    public Asset withTenantId(String tenantId) {
        this.tenantId = tenantId;
        return this;
    }

    public Asset withNamespace(String namespace) {
        this.namespace = namespace;
        return this;
    }

    @AssertTrue(message = "the full id must match \"" + FULL_ID_PATTERN + "\"")
    @JsonIgnore
    public boolean isFullIdMatchingThePattern() {
        Object fullId = metadata == null ? null : metadata.get(FULL_ID_METADATA_KEY);
        return fullId == null || fullId.toString().matches(FULL_ID_PATTERN);
    }

    @AssertTrue(message = "a condition field must be an asset field or metadata.<key>")
    @JsonIgnore
    public boolean isEveryConditionFieldReadable() {
        return ListUtils.emptyOnNull(assetActions).stream()
            .flatMap(action -> ListUtils.emptyOnNull(action.when()).stream())
            .map(FieldCondition::field)
            .allMatch(field -> field == null || CONDITION_FIELDS.contains(field)
                || (field.startsWith(METADATA_PREFIX) && field.length() > METADATA_PREFIX.length()));
    }

    public Asset withAssetActions(List<FlowAction> assetActions) {
        this.assetActions = assetActions;
        return this;
    }

    public Asset withDisplayName(String displayName) {
        this.displayName = displayName;
        return this;
    }

    /** Adds a parent to the ones this asset has, in place of the one with the same id if any; {@code null} adds nothing. */
    public Asset withPartOf(AssetRelationRef parent) {
        if (parent == null) {
            return this;
        }
        List<AssetRelationRef> parents = new ArrayList<>(ListUtils.emptyOnNull(this.partOf));
        parents.replaceAll(existing -> Objects.equals(existing.id(), parent.id()) ? parent : existing);
        if (!parents.contains(parent)) {
            parents.add(parent);
        }
        this.partOf = parents;
        return this;
    }

    /** Takes this asset out of one parent once a task writes it, the others being kept. */
    public Asset withoutPartOf(String parentId) {
        return this.withPartOf(new AssetRelationRef(parentId, null, null, null, true));
    }

    /**
     * Keeps the parents {@code stored} has next to the declared ones, except those declared as removed, for a writer that only knows its own parent. An asset
     * that declares no parent, or an empty list to remove them all, is left as it is.
     *
     * @param stored {@code null} when this asset is new
     */
    public Asset keepPartOf(@Nullable Asset stored) {
        if (!ListUtils.isEmpty(this.partOf)) {
            this.partOf = distinctParents(ListUtils.concat(stored == null ? null : stored.getPartOf(), this.partOf));
        }
        return this;
    }

    /** Sets every parent of this asset; {@code null} leaves the stored ones as they are once it is written. */
    public Asset withPartOf(List<AssetRelationRef> partOf) {
        this.partOf = partOf;
        return this;
    }

    public Asset withRelated(List<AssetRelationRef> related) {
        this.related = related;
        return this;
    }

    public Asset withDependsOn(List<AssetRelationRef> dependsOn) {
        this.dependsOn = dependsOn;
        return this;
    }

    /** The storage keeps microseconds: a finer date would differ from the stored one when a caller sends it back. */
    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}
