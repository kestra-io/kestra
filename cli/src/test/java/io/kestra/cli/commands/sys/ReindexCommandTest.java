package io.kestra.cli.commands.sys;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.kestra.cli.ConsoleCapture;
import io.kestra.core.migration.MigrationRunnerInterface;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.repositories.LocalFlowRepositoryLoader;
import io.kestra.core.tenant.TenantService;

import io.micronaut.configuration.picocli.PicocliRunner;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.env.Environment;
import io.micronaut.runtime.server.EmbeddedServer;

import static org.assertj.core.api.Assertions.assertThat;

class ReindexCommandTest {
    @Test
    void reindexFlow() throws Exception {
        URL directory = ReindexCommandTest.class.getClassLoader().getResource("flows/same");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out));

        try (ApplicationContext ctx = ApplicationContext.run(Environment.CLI, Environment.TEST)) {
            ctx.getBean(MigrationRunnerInterface.class).runAlways();

            EmbeddedServer embeddedServer = ctx.getBean(EmbeddedServer.class);
            embeddedServer.start();

            // load the flows
            LocalFlowRepositoryLoader flowRepositoryLoader = ctx.getBean(LocalFlowRepositoryLoader.class);
            flowRepositoryLoader.load(directory);

            // then we reindex them
            String[] reindexArgs = {
                "--type",
                "flow",
            };
            Integer call = PicocliRunner.call(ReindexCommand.class, ctx, reindexArgs);
            assertThat(call).isZero();
            // in local it reindex 3 flows and in CI 4 for an unknown reason
            assertThat(out.toString()).contains("Successfully reindex");
        } catch (IOException | URISyntaxException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void reindexKeepsDraftsAsDrafts() throws Exception {
        try (ApplicationContext ctx = ApplicationContext.run(Environment.CLI, Environment.TEST)) {
            ctx.getBean(MigrationRunnerInterface.class).runAlways();

            EmbeddedServer embeddedServer = ctx.getBean(EmbeddedServer.class);
            embeddedServer.start();

            FlowRepositoryInterface flowRepository = ctx.getBean(FlowRepositoryInterface.class);
            String source = """
                id: draft-flow
                namespace: io.kestra.cli

                tasks:
                - id: date
                  type: io.kestra.plugin.core.debug.Return
                  format: "{{taskrun.startDate}}"
                """;
            flowRepository.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, source).toBuilder().draft(true).build());

            var result = ConsoleCapture.run(() -> PicocliRunner.call(ReindexCommand.class, ctx, new String[] { "--type", "flow" }));

            assertThat(result.value()).isZero();
            Flow latest = flowRepository.findById(TenantService.MAIN_TENANT, "io.kestra.cli", "draft-flow").orElseThrow();
            assertThat(latest.getRevision()).isEqualTo(1);
            assertThat(latest.isDraft()).isTrue();
        }
    }

    @Test
    void reindexContinuesAfterAFlowThatCannotBeSaved() throws Exception {
        try (ApplicationContext ctx = ApplicationContext.run(Environment.CLI, Environment.TEST)) {
            ctx.getBean(MigrationRunnerInterface.class).runAlways();

            EmbeddedServer embeddedServer = ctx.getBean(EmbeddedServer.class);
            embeddedServer.start();

            FlowRepositoryInterface flowRepository = ctx.getBean(FlowRepositoryInterface.class);
            String broken = """
                id: broken-flow
                namespace: io.kestra.cli
                unknownProperty: true

                tasks:
                - id: date
                  type: io.kestra.plugin.core.debug.Return
                  format: "{{taskrun.startDate}}"
                """;
            flowRepository.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, broken));

            String valid = """
                id: valid-flow
                namespace: io.kestra.cli

                tasks:
                - id: date
                  type: io.kestra.plugin.core.debug.Return
                  format: "{{taskrun.startDate}}"
                """;
            flowRepository.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, valid).toBuilder().draft(true).build());

            var result = ConsoleCapture.run(() -> PicocliRunner.call(ReindexCommand.class, ctx, new String[] { "--type", "flow" }));

            assertThat(result.value()).isNotZero();
            assertThat(result.err()).contains("io.kestra.cli.broken-flow");
            assertThat(result.out()).contains("Successfully reindex 1 flow(s)");
            Flow reindexed = flowRepository.findById(TenantService.MAIN_TENANT, "io.kestra.cli", "valid-flow").orElseThrow();
            assertThat(reindexed.isDraft()).isTrue();
        }
    }

    @Test
    void shouldFailWithAClearMessageWhenTypeIsMissing() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setErr(new PrintStream(err));

        int exitCode = PicocliRunner.execute(ReindexCommand.class, List.of(Environment.TEST), new String[0]);

        assertThat(exitCode).isNotZero();
        assertThat(err.toString()).contains("Missing required option").contains("--type");
    }

    @Test
    void shouldFailWithAClearMessageWhenTypeIsUnsupported() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setErr(new PrintStream(err));

        int exitCode = PicocliRunner.execute(ReindexCommand.class, List.of(Environment.TEST), new String[] { "--type", "execution" });

        assertThat(exitCode).isNotZero();
        assertThat(err.toString()).contains("Unsupported enum value 'execution'").contains("FLOW");
    }
}