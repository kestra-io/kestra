import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {ref} from "vue"
import KsSettingRow from "./KsSettingRow.vue"
import KsSettingsSection from "./KsSettingsSection.vue"
import KsSettingsPage from "../../Basic/KsContainer/KsSettingsPage.vue"
import KsSwitch from "../../Form/KsSwitch.vue"
import KsSelect from "../../Form/KsSelect/KsSelect.vue"
import KsOption from "../../Form/KsSelect/KsOption.vue"
import KsInput from "../../Form/KsInput.vue"

const meta: Meta<typeof KsSettingRow> = {
    title: "Components/Data/KsSettings",
    component: KsSettingRow,
    subcomponents: {KsSettingsSection, KsSettingsPage},
    tags: ["autodocs"],
    argTypes: {
        label: {control: "text"},
        description: {control: "text"},
        stacked: {control: "boolean"},
        required: {control: "boolean"},
    },
    parameters: {
        docs: {description: {component: "The settings page layout: `KsSettingsPage` is a centred 600px column, `KsSettingsSection` an `h2` heading over a flush card, and `KsSettingRow` a row inside it with a label, a one-line description (`description` prop or `#description` slot) and the control on the right. `stacked` puts the control under the label for wide controls, `required` adds a star before the label."}},
    },
}
export default meta
type Story = StoryObj<typeof KsSettingRow>

const LOG_LEVELS = ["TRACE", "DEBUG", "INFO", "WARN", "ERROR"]

const settingsPage = {
    components: {KsSettingsPage, KsSettingsSection, KsSettingRow, KsSwitch, KsSelect, KsOption, KsInput},
    setup() {
        return {
            logLevel: ref("INFO"),
            autoRefresh: ref(true),
            environment: ref("Production"),
            template: ref("id: my-flow\nnamespace: company.team"),
            levels: LOG_LEVELS,
        }
    },
    template: `
        <ks-settings-page>
            <ks-settings-section heading="Main configuration">
                <ks-setting-row label="Default log level" description="Minimum log level shown in execution logs.">
                    <ks-select v-model="logLevel" fit>
                        <ks-option v-for="level in levels" :key="level" :label="level" :value="level" />
                    </ks-select>
                </ks-setting-row>
                <ks-setting-row label="Auto-refresh" description="Reload lists in the background.">
                    <ks-switch v-model="autoRefresh" />
                </ks-setting-row>
                <ks-setting-row stacked label="Default flow template" description="YAML used when a new flow is created.">
                    <ks-input v-model="template" type="textarea" :rows="3" />
                </ks-setting-row>
            </ks-settings-section>
            <ks-settings-section heading="Theme">
                <ks-setting-row required label="Environment name" description="Shown in the top bar of every page.">
                    <ks-input v-model="environment" />
                </ks-setting-row>
            </ks-settings-section>
        </ks-settings-page>
    `,
}

export const Row: Story = {
    render: (args) => ({
        components: {KsSettingsSection, KsSettingRow, KsSwitch},
        setup() { return {args, enabled: ref(true)} },
        template: `
            <div style="padding:24px;max-width:600px">
                <ks-settings-section heading="Section">
                    <ks-setting-row v-bind="args">
                        <ks-switch v-model="enabled" />
                    </ks-setting-row>
                </ks-settings-section>
            </div>
        `,
    }),
    args: {label: "Auto-refresh", description: "Reload lists in the background.", stacked: false, required: false},
}

export const SettingsPage: Story = {
    parameters: {controls: {disable: true}},
    render: () => settingsPage,
}

export const SettingsPageDark: Story = {
    parameters: {controls: {disable: true}},
    globals: {theme: "dark"},
    render: () => settingsPage,
}

export const Required: Story = {
    ...Row,
    args: {label: "Tenant ID", description: "Used in every API path of the tenant.", required: true},
}

export const Stacked: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsSettingsSection, KsSettingRow, KsInput},
        setup() { return {value: ref("id: my-flow\nnamespace: company.team")} },
        template: `
            <div style="padding:24px;max-width:600px">
                <ks-settings-section heading="Section">
                    <ks-setting-row stacked label="Default flow template" description="YAML used when a new flow is created.">
                        <ks-input v-model="value" type="textarea" :rows="3" />
                    </ks-setting-row>
                </ks-settings-section>
            </div>
        `,
    }),
}

export const DescriptionSlot: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsSettingsSection, KsSettingRow, KsSwitch},
        setup() { return {enabled: ref(false)} },
        template: `
            <div style="padding:24px;max-width:600px">
                <ks-settings-section heading="Section">
                    <ks-setting-row label="Keyboard shortcuts" description="Replaced by the slot">
                        <template #description>Press <kbd>?</kbd> anywhere to list them.</template>
                        <ks-switch v-model="enabled" />
                    </ks-setting-row>
                </ks-settings-section>
            </div>
        `,
    }),
}

export const NoDescription: Story = {
    ...Row,
    args: {label: "Show the sidebar"},
}

export const LongText: Story = {
    ...Row,
    args: {
        label: "Maximum retention for processed executions and their logs across every namespace",
        description: "Executions older than this are purged together with their logs, metrics and outputs, and cannot be restored afterwards.",
    },
}
