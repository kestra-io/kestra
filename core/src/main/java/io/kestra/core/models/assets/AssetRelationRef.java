package io.kestra.core.models.assets;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.kestra.core.models.namespaces.NamespaceInterface;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * A reference to another asset of the same tenant.
 *
 * @param hidden {@code true} only on a reference returned to a reader who may not see the referenced asset, in
 *        which case {@code id}, {@code namespace} and {@code role} are all null. Never stored; written back in an
 *        asset's {@code partOf}, it is ignored.
 * @param removed {@code true} only on a {@code partOf} a task writes, to take the asset out of that parent and leave
 *        the others alone. Never stored.
 */
@Schema(title = "A reference to another asset of the same tenant.")
public record AssetRelationRef(
    @NotBlank
    @Pattern(regexp = Asset.ID_PATTERN)
    @Size(min = 1, max = Asset.ID_MAX_LENGTH)
    @Schema(title = "The id of the referenced asset.") String id,

    @Nullable
    @Pattern(regexp = NamespaceInterface.ID_PATTERN)
    @Size(min = 1, max = 150)
    @Schema(title = "The namespace of the referenced asset, informational: asset ids are unique per tenant.") String namespace,

    @Nullable
    @Size(max = 100)
    @Schema(title = "The role this asset plays in the relation, for example primary or backup.") String role,

    @Nullable
    @JsonInclude(JsonInclude.Include.NON_NULL)
    // Not READ_ONLY: a read-only property makes the SDK generator split writable types and drop the map properties (Asset.metadata) of every schema that references this one.
    @Schema(
        title = "Set when the referenced asset is in a namespace the caller may not see, in which case the reference carries no id, namespace or role."
    ) Boolean hidden,

    @Nullable
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(title = "In the `partOf` a task writes, set to `true` to take the asset out of this parent and keep the others.") Boolean removed) {

    public static final AssetRelationRef HIDDEN = new AssetRelationRef(null, null, null, true, null);

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public AssetRelationRef {
        id = Asset.normalizeId(id);
        removed = Boolean.TRUE.equals(removed) ? true : null;
    }

    public AssetRelationRef(String id, @Nullable String namespace, @Nullable String role) {
        this(id, namespace, role, null, null);
    }

    /** Lets a declaration give the bare id in place of an object. */
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static AssetRelationRef of(String id) {
        return new AssetRelationRef(id, null, null);
    }
}
