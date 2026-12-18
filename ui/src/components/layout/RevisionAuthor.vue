<template>
    <div class="author">
        <KsAvatar :size="24">{{ author.name.charAt(0).toUpperCase() }}</KsAvatar>
        <div class="who">
            <span class="name">{{ author.name }}</span>
            <KsDateAgo v-if="author.updated" :date="author.updated" />
            <component
                :is="author.commitUrl ? 'a' : 'span'"
                v-if="author.commit"
                class="commit"
                :href="author.commitUrl"
                target="_blank"
                rel="noopener"
                :title="author.message"
            >
                <SourceCommit />
                <code>{{ author.commit }}</code>
                <span v-if="author.message" class="message">{{ author.message }}</span>
            </component>
        </div>
    </div>
</template>

<script setup lang="ts">
    import SourceCommit from "vue-material-design-icons/SourceCommit.vue"

    defineProps<{
        author: {name: string; updated?: string; commit?: string; commitUrl?: string; message?: string}
    }>()
</script>

<style scoped lang="scss">
    .author {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-3);
    }

    .who {
        display: flex;
        flex-direction: column;
        min-width: 0;
        line-height: 1.3;
    }

    .name {
        color: var(--ks-text-primary);
        overflow: hidden;
        text-overflow: ellipsis;
        white-space: nowrap;
    }

    .commit {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-1);
        min-width: 0;
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-secondary);
        text-decoration: none;

        code {
            font-family: var(--ks-font-family-mono);
        }

        .message {
            overflow: hidden;
            text-overflow: ellipsis;
            white-space: nowrap;
        }

        &:is(a):hover {
            color: var(--ks-text-link);
        }
    }
</style>
