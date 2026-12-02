<template>
    <div class="dot-node" :class="[classes, tracedPathClasses]">
        <Handle type="source" class="custom-handle" :position="sourcePosition" />
        <div class="dot" :class="classes">
            <CircleIcon :class="{'error-branch': data.node.branchType === 'ERROR'}" class="circle" :size="5" />
        </div>
        <Handle type="target" class="custom-handle" :position="targetPosition" />
    </div>
</template>

<script setup lang="ts">
    import {computed} from "vue"
    import {Handle, Position} from "@xyflow/vue"
    import CircleIcon from "vue-material-design-icons/Circle.vue"
    import * as Utils from "../utils/utils"
    import {useTracedPathClasses} from "../composables/useTracedPathClasses"

    defineOptions({name: "Dot", inheritAttrs: false})

    const {id, data, sourcePosition, targetPosition} = defineProps<{
        id?: string;
        data: {unused?: boolean; node: {type: string; branchType?: string}};
        sourcePosition?: Position;
        targetPosition?: Position;
    }>()

    const tracedPathClasses = useTracedPathClasses(() => id)

    const classes = computed(() => ({
        "unused-path": data.unused,
        [Utils.afterLastDot(data.node.type) as string]: true,
    }))
</script>

<style scoped>
    .custom-handle {
        visibility: hidden;
    }

    .dot-node {
        position: absolute;
        inset: 0;
        display: flex;
        align-items: center;
        justify-content: center;
    }

    /* A joint in the line, not something to press: filled at full strength it outweighed the
       1.5px dashed stroke it punctuates, and read as the affordance the `+` actually is. */
    .dot {
        display: flex;
        flex-direction: column;
        align-items: center;
        color: var(--ks-topology-dash);
        opacity: 0.4;
    }

    .error-branch {
        color: var(--ks-text-error);
    }
</style>
