package io.kestra.core.models.flows;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GenericFlowTest {

    @Test
    void shouldIgnoreWhereTheRevisionComesFromWhenItIsWrittenInTheSource() throws Exception {
        // Given
        String source = "id: forged\nnamespace: company.sales\ngit:\n  syncId: another-sync\n  commitSha: deadbeef\ntasks: []\n";

        // When
        GenericFlow flow = GenericFlow.fromYaml("main", source);

        // Then
        assertThat(flow.getGit()).isNull();
        assertThat(flow.getAdditionalProperties()).doesNotContainKey("git");
    }
}
