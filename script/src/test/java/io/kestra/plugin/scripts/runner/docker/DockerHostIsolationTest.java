package io.kestra.plugin.scripts.runner.docker;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DockerHostIsolationTest {
    @Test
    void shouldRejectPrivilegedWhenNotEnabled() {
        assertThatThrownBy(() -> Docker.checkHostIsolation(true, null, false, true))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("privileged-enabled");
    }

    @Test
    void shouldAllowPrivilegedWhenEnabledOrNotRequested() {
        assertThatCode(() -> Docker.checkHostIsolation(true, null, true, false)).doesNotThrowAnyException();
        assertThatCode(() -> Docker.checkHostIsolation(false, null, false, false)).doesNotThrowAnyException();
    }

    @Test
    void shouldRejectSharedNetworkModeWhenNotEnabled() {
        for (String mode : new String[] { "host", " HOST ", "container:abc", "Container:ABC" }) {
            assertThatThrownBy(() -> Docker.checkHostIsolation(false, mode, true, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("host-network-enabled");
        }
    }

    @Test
    void shouldAllowIsolatedNetworkModesWhenNotEnabled() {
        for (String mode : new String[] { "bridge", "none", "my-network", "" }) {
            assertThatCode(() -> Docker.checkHostIsolation(false, mode, false, false)).doesNotThrowAnyException();
        }
    }

    @Test
    void shouldAllowSharedNetworkModeWhenEnabled() {
        assertThatCode(() -> Docker.checkHostIsolation(false, "host", false, true)).doesNotThrowAnyException();
    }
}
