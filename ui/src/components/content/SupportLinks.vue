<template>
    <h2 class="support-title">
        {{ title }}
    </h2>
    <div class="support-links-row">
        <a data-test="support-links-support-link" v-for="button in buttons" :key="button.label" :href="button.href" class="support-link">
            <component :is="button.icon" />
            <h3>{{ button.label }}</h3>
            <p>{{ button.description }}</p>
        </a>
    </div>
</template>

<script setup lang="ts">
    import GithubIcon from "vue-material-design-icons/Github.vue"
    import SlackIcon from "vue-material-design-icons/Slack.vue"
    import LifebuoyIcon from "vue-material-design-icons/Lifebuoy.vue"
    import {useI18n} from "vue-i18n"

    defineProps<{
        title: string
    }>()

    const {t} = useI18n()

    const buttons = [
        {
            label: t("support_links.slack_title"),
            description: t("support_links.slack_description"),
            href: "https://kestra.io/slack?utm_source=app&utm_medium=referral&utm_campaign=support-link",
            icon: SlackIcon,
        },
        {
            label: "GitHub",
            description: t("support_links.github_description"),
            href: "https://github.com/kestra-io/kestra",
            icon: GithubIcon,
        },
        {
            label: t("support_links.help_center_title"),
            description: t("support_links.help_center_description"),
            href: "https://kestra.io/demo?utm_source=app&utm_medium=referral&utm_campaign=support-link",
            icon: LifebuoyIcon,
        },
    ]
</script>

<style scoped>
h2.support-title{
    border: none;
    font-size: var(--ks-font-size-lg);
    margin-top: 3rem;
    margin-bottom: 1rem;
    padding: 0;
    font-weight: var(--ks-font-weight-semibold);
}
.support-links-row{
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
    gap: 1rem;
    margin-bottom: 3rem;
}
.support-link{
    padding: 1rem;
    border-radius: .5rem;
    border: 1px solid var(--ks-border-default);
    span{
        font-size: var(--ks-font-size-xl);
        color: var(--ks-text-primary);
        margin-bottom: 1rem;
    }
    h3{
        font-size: var(--ks-font-size-lg);
        padding: 0;
        margin: 0;
    }
    p{
        margin-top: .5rem;
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-secondary);
        line-height: 1.6em;
    }
    &:hover{
        border-color: var(--ks-border-strong);
    }
}
</style>
