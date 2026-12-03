import {describe, expect, test} from "vitest";
import {mount} from "@vue/test-utils";
import {createI18n} from "vue-i18n";

import TimeSelect from "../../../../../src/components/executions/date-select/TimeSelect.vue";
import DateSelect from "../../../../../src/components/executions/date-select/DateSelect.vue";

function mountTimeSelect(timeRange?: string) {
    return mount(TimeSelect, {
        props: {
            fromNow: false,
            allowInfinite: true,
            allowCustom: true,
            clearable: true,
            includeNever: true,
            timeRange,
        },
        global: {
            plugins: [createI18n({legacy: false, locale: "en", messages: {en: {}}, missingWarn: false, fallbackWarn: false})],
            stubs: {DateSelect: true, "el-tooltip": true, "el-input": true},
        },
    });
}

describe("TimeSelect with includeNever", () => {
    test("picking Never emits an undefined range", async () => {
        const wrapper = mountTimeSelect();

        await wrapper.getComponent(DateSelect).vm.$emit("change", "never");

        expect(wrapper.emitted("update:modelValue")?.at(-1)).toEqual([{timeRange: undefined}]);
    });

    test("picking Never clears a prefilled custom duration", async () => {
        const wrapper = mountTimeSelect("PT2H59M1S");
        const emittedBefore = wrapper.emitted("update:modelValue")?.length ?? 0;

        await wrapper.getComponent(DateSelect).vm.$emit("change", "never");

        const emitted = wrapper.emitted("update:modelValue") ?? [];
        expect(emitted.length).toBe(emittedBefore + 1);
        expect(emitted.at(-1)).toEqual([{timeRange: undefined}]);
    });

    test("picking a preset still emits that duration", async () => {
        const wrapper = mountTimeSelect();

        await wrapper.getComponent(DateSelect).vm.$emit("change", "PT1H");

        expect(wrapper.emitted("update:modelValue")?.at(-1)).toEqual([{timeRange: "PT1H"}]);
    });

    test("the select option for Never is not undefined", () => {
        const wrapper = mountTimeSelect();

        const options = wrapper.getComponent(DateSelect).props("options") as {value?: string, label: string}[];

        expect(options.find(option => option.label === "datepicker.never")?.value).toBe("never");
    });
});
