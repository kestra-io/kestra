package io.kestra.cli.commands.sys;

import java.util.ArrayList;
import java.util.List;

import io.kestra.cli.AbstractCommand;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.services.FlowService;
import io.kestra.core.utils.Enums;

import io.micronaut.context.ApplicationContext;
import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import picocli.CommandLine;

@CommandLine.Command(
    name = "reindex",
    description = "Reindex all records of a type: read them from the database then update them",
    mixinStandardHelpOptions = true
)
@Slf4j
public class ReindexCommand extends AbstractCommand {
    @Inject
    private ApplicationContext applicationContext;

    @CommandLine.Spec
    private CommandLine.Model.CommandSpec spec;

    @CommandLine.Option(names = { "-t", "--type" }, description = "The type of the records to reindex, only 'flow' is supported for now.", required = true)
    private String type;

    @Override
    public Integer call() throws Exception {
        super.call();

        switch (parseType()) {
            case FLOW -> {
                FlowRepositoryInterface flowRepository = applicationContext.getBean(FlowRepositoryInterface.class);
                FlowService flowService = applicationContext.getBean(FlowService.class);

                List<Flow> allFlow = flowRepository.findAllForAllTenants();
                List<String> notReindexed = new ArrayList<>();
                int reindexed = 0;
                for (Flow flow : allFlow) {
                    Flow withSource = flowRepository.findByIdWithSource(flow.getTenantId(), flow.getNamespace(), flow.getId()).orElse(null);
                    if (withSource == null) {
                        continue;
                    }
                    try {
                        // the draft flag is not part of the source, so parsing loses it and the saved revision would be published
                        flowService.update(GenericFlow.of(withSource).toBuilder().draft(withSource.isDraft()).build(), withSource);
                        reindexed++;
                    } catch (Exception e) {
                        log.error("Unable to reindex flow '{}' in namespace '{}'.", withSource.getId(), withSource.getNamespace(), e);
                        notReindexed.add(withSource.getNamespace() + "." + withSource.getId());
                    }
                }

                stdOut("Successfully reindex " + reindexed + " flow(s).");
                if (!notReindexed.isEmpty()) {
                    stdErr("Unable to reindex " + notReindexed.size() + " flow(s): " + String.join(", ", notReindexed) + ".");
                    return 1;
                }
            }
        }

        return 0;
    }

    private ReindexType parseType() {
        try {
            return Enums.getForNameIgnoreCase(type, ReindexType.class);
        } catch (IllegalArgumentException e) {
            throw new CommandLine.ParameterException(this.spec.commandLine(), e.getMessage());
        }
    }

    public enum ReindexType {
        FLOW
    }
}
