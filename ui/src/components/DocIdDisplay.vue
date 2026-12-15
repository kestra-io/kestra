<template>
    <KsButton v-if="showDocId" type="primary" class="app-id-display-box" @click="Utils.copy(text);clipboardSuccess()" data-test="doc-id-display-copy">
        {{ text }}
        <CheckCircle
            v-if="copied"
        />
        <ContentCopy
            v-else
            class="copy-button"
        />
    </KsButton>
</template>

<script setup lang="ts">
    import {computed, ref} from "vue"
    import {useRoute} from "vue-router"
    import {useDocStore} from "../stores/doc"
    import * as Utils from "../utils/utils"
    import ContentCopy from "vue-material-design-icons/ContentCopy.vue"
    import CheckCircle from "vue-material-design-icons/CheckCircle.vue"

    const docStore = useDocStore()
    const route = useRoute()

    const showDocId = computed(() => route.query["showDocId"] !== undefined)

    const text = computed(() => `docId: ${docStore.docId}`)

    const copied = ref(false)

    function clipboardSuccess() {
        copied.value = true
        setTimeout(() => {
            copied.value = false
        }, 2000)
    }
</script>

<style scoped>
.app-id-display-box {
    position: fixed;
    top: 0;
    left: 0;
    z-index: 2000;
}
</style>
