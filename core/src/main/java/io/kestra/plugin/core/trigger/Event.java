package io.kestra.plugin.core.trigger;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonFormat;

import io.kestra.core.events.EventTypes;
import io.kestra.core.events.ExternalEvents;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.triggers.TriggerOutput;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import lombok.experimental.SuperBuilder;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Trigger a flow when an event is emitted on the Kestra event bus.",
    description = """
        Starts an execution for every event whose type matches one of the `on.types` patterns and for which the trigger's `when` renders a truthy value (`true`, a non-empty string, a non-zero number).

        A pattern is an exact type such as `sales.order.created` or a prefix such as `sales.order.*`. Types starting with `kestra.` are reserved.

        Only events emitted in the same tenant start the flow, unless `on.external` accepts those another tenant shares.

        `when` filters the events: it is evaluated once per event with the event in scope as `trigger.event` (`trigger.event.type`, `trigger.event.subject`, `trigger.event.namespace`, `trigger.event.source`, `trigger.event.data`, `trigger.event.correlationId`, ...) and the flow as `flow` (`flow.id`, `flow.namespace`, `flow.tenantId`). `trigger.event.source` is the producing flow as `/{tenant}/flows/{namespace}/{flowId}`, for example `/main/flows/company.sales/create_order`. Narrow on the producer there, for example `{{ trigger.event.namespace == 'sales' or trigger.event.namespace | startsWith('sales.') }}`. It runs in the scheduler on a restricted engine, so functions such as `secret`, `kv`, `http` or `read` are not available, and an expression that fails to render starts no execution. `stopAfter` and `allowConcurrent` have no effect on this trigger.

        The execution also gets the event under `trigger.event`."""
)
@Plugin(
    examples = {
        @Example(
            title = "Start a flow whenever an order is created.",
            full = true,
            code = """
                id: ship_order
                namespace: company.shipping

                tasks:
                  - id: log
                    type: io.kestra.plugin.core.log.Log
                    message: "Shipping order {{ trigger.event.data.orderId }}"

                triggers:
                  - id: on_order_created
                    type: io.kestra.plugin.core.trigger.Event
                    on:
                      types:
                        - sales.order.created
                """
        ),
        @Example(
            title = "Start a flow for every order event of a given producer and a large amount.",
            full = true,
            code = """
                id: review_large_orders
                namespace: company.risk

                tasks:
                  - id: log
                    type: io.kestra.plugin.core.log.Log
                    message: "Reviewing {{ trigger.event.subject }}"

                triggers:
                  - id: on_large_order
                    type: io.kestra.plugin.core.trigger.Event
                    on:
                      types: sales.order.*
                    when: "{{ trigger.event.namespace == 'company.sales' and trigger.event.data.amount > 1000 }}"
                """
        ),
        @Example(
            title = "Start a flow for the orders other tenants share with this one.",
            full = true,
            code = """
                id: consolidate_orders
                namespace: company.finance

                tasks:
                  - id: log
                    type: io.kestra.plugin.core.log.Log
                    message: "Booking {{ trigger.event.subject }}"

                triggers:
                  - id: on_shared_order
                    type: io.kestra.plugin.core.trigger.Event
                    on:
                      types: sales.order.created
                      external:
                        tenants:
                          - sales
                          - partner_*
                """
        )
    }
)
public class Event extends AbstractTrigger implements TriggerOutput<Event.Output> {
    @NotNull
    @Valid
    @Schema(title = "The events to listen to.")
    private On on;

    @SuperBuilder
    @NoArgsConstructor
    @Getter
    @ToString
    @EqualsAndHashCode
    public static class On {
        @NotEmpty
        @JsonFormat(with = JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
        @Schema(
            title = "The event types to match.",
            description = "Exact types such as `sales.order.created`, or prefixes ending with `.*` such as `sales.order.*`. Types starting with `kestra.` are reserved."
        )
        private List<String> types;

        @Nullable
        @Valid
        @Schema(
            title = "The events of other tenants to accept.",
            description = "Without this block, only events emitted in the same tenant are accepted, even when an Event Share delivers others."
        )
        private ExternalEvents external;

        @AssertTrue(message = "Each type must be a valid event type, optionally ending with '.*', and must not start with 'kestra.'.")
        boolean isTypesValid() {
            return types == null || types.stream().allMatch(EventTypes::isValidPattern);
        }
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "The event that started the execution.")
        private final Map<String, Object> event;
    }
}
