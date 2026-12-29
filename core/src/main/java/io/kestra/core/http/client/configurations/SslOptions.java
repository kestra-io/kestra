package io.kestra.core.http.client.configurations;

import io.kestra.core.models.property.Property;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class SslOptions {
    @Schema(
        title = "Whether to disable checking of the remote SSL certificate.",
        description = "When `true`, any certificate and any hostname are accepted, which makes the connection insecure: use it for testing only. When `false` or unset, the certificate and hostname are verified."
    )
    private final Property<Boolean> insecureTrustAllCertificates;
}
