package io.kestra.core.events;

import java.util.List;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonFormat;

import io.kestra.core.utils.ListUtils;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;

/**
 * The events of other tenants an Event trigger or a WaitForEvent task accepts. Without it, they accept none.
 */
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Getter
@ToString
@EqualsAndHashCode
public class ExternalEvents {
    private static final String WILDCARD = "*";
    private static final Pattern VALID_PATTERN = Pattern.compile("^(\\*|[a-z0-9][a-z0-9_-]*\\*?)$");

    @NotEmpty
    @JsonFormat(with = JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
    @Schema(
        title = "The tenants whose events are accepted.",
        description = "Exact tenant ids such as `sales`, prefixes ending with `*` such as `partner_*`, or `*` for every tenant. An Event Share from that tenant must still deliver the event."
    )
    private List<String> tenants;

    @AssertTrue(message = "Each tenant in 'external.tenants' must be a tenant id, optionally ending with '*', or '*'.")
    boolean isTenantsValid() {
        return ListUtils.emptyOnNull(tenants).stream().allMatch(tenant -> tenant != null && VALID_PATTERN.matcher(tenant).matches());
    }

    /**
     * @return the accepted tenants, empty when the block is absent
     */
    public static List<String> tenantsOf(@Nullable ExternalEvents external) {
        return external == null ? List.of() : ListUtils.emptyOnNull(external.tenants);
    }

    public static boolean matches(String pattern, String tenantId) {
        return pattern.endsWith(WILDCARD) ? tenantId.startsWith(pattern.substring(0, pattern.length() - WILDCARD.length())) : pattern.equals(tenantId);
    }
}
