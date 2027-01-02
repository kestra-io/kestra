import {describe, expect, it, beforeEach, afterEach} from "vitest";
import {mount} from "@vue/test-utils";
import {createI18n} from "vue-i18n";
import moment from "moment-timezone";

import {storageKeys} from "../../../../../utils/constants";
import DateColumn from "./Date.vue";

const FIELD = "2026-07-24T13:16:00.000Z";
const TIMEZONE = "America/Los_Angeles";

const mountColumn = (props: {field?: string; upcoming?: boolean}) => mount(DateColumn, {
    props,
    global: {
        plugins: [createI18n({legacy: false, locale: "en", messages: {en: {dashboards: {overdue: "Overdue — {date}"}}}})],
    },
});

describe("dashboard table Date column", () => {
    beforeEach(() => localStorage.clear());
    afterEach(() => localStorage.clear());

    it("should format in the timezone from settings rather than the machine one", () => {
        localStorage.setItem(storageKeys.TIMEZONE_STORAGE_KEY, TIMEZONE);

        const wrapper = mountColumn({field: FIELD});

        expect(wrapper.text()).toBe(moment(FIELD).tz(TIMEZONE).format("llll"));
    });

    // The format used to be read once at module scope, so a change in Settings only took
    // effect after a full reload.
    it("should honour the date format from settings alongside the timezone", () => {
        localStorage.setItem(storageKeys.TIMEZONE_STORAGE_KEY, TIMEZONE);
        localStorage.setItem(storageKeys.DATE_FORMAT_STORAGE_KEY, "YYYY-MM-DD HH:mm");

        const wrapper = mountColumn({field: FIELD});

        // 13:16 UTC is 06:16 in Los Angeles, so a wrong timezone shows a different hour.
        expect(wrapper.text()).toBe("2026-07-24 06:16");
    });

    it("should render nothing when there is no field", () => {
        expect(mountColumn({}).text()).toBe("");
    });

    it("should flag an upcoming date already past as overdue", () => {
        const past = moment().subtract(1, "hour").toISOString();
        const wrapper = mountColumn({field: past, upcoming: true});

        expect(wrapper.find("span").classes()).toContain("overdue");
        expect(wrapper.text()).toMatch(/^Overdue — /);
    });

    it("should not flag an upcoming date still ahead", () => {
        const wrapper = mountColumn({field: moment().add(1, "hour").toISOString(), upcoming: true});

        expect(wrapper.find("span").classes()).not.toContain("overdue");
    });

    it("should not flag a past date that is not an upcoming one", () => {
        const wrapper = mountColumn({field: moment().subtract(1, "hour").toISOString()});

        expect(wrapper.find("span").classes()).not.toContain("overdue");
    });
});
