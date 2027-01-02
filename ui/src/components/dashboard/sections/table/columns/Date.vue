<template>
    <span :class="{overdue}"> {{ overdue ? $t("dashboards.overdue", {date}) : date }}</span>
</template>

<script setup lang="ts">
    import {computed} from "vue";
    import moment from "moment-timezone";
    import {date as dateFilter} from "../../../../../utils/filters";

    const props = defineProps({
        field: {
            type: String,
            default: undefined,
        },
        upcoming: {
            type: Boolean,
            default: false,
        },
    });

    const formatDateIfPresent = (rawDate: string|undefined) => {
        if(rawDate){
            // moment(date) always return a Moment, if the date is undefined, it will return current date, we don't want that here
            return dateFilter(rawDate);
        } else {
            return undefined;
        }
    }
    const date = computed(() => formatDateIfPresent(props.field));

    // A due date already past means the trigger is stuck, not that the date is wrong, so the row
    // stays visible and says so rather than reading as an ordinary upcoming run.
    const overdue = computed(() => Boolean(props.upcoming && props.field && moment(props.field).isBefore(moment())));
</script>

<style scoped lang="scss">
    .overdue {
        color: var(--ks-content-warning);
    }
</style>
