<template>
    <BaseEdge :path="path" :markerEnd="markerEnd" :style="style" />
</template>

<script setup lang="ts">
    import {computed} from "vue"
    import {BaseEdge} from "@xyflow/vue"
    import type {CSSProperties} from "vue"
    import {routedPath} from "../../utils/dagRouting"
    import type {Point} from "../../utils/dagRouting"

    const props = defineProps<{
        data?: unknown;
        markerEnd?: string;
        style?: CSSProperties;
    }>()

    const points = (data: unknown): Point[] => {
        const value = typeof data === "object" && data !== null ? (data as {points?: unknown}).points : undefined
        return Array.isArray(value) ? value as Point[] : []
    }

    const path = computed(() => routedPath(points(props.data)))
</script>
