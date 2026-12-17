import type {Component} from "vue"
import {computed, defineAsyncComponent} from "vue"
import {useRoute} from "vue-router"

import {useI18n} from "vue-i18n"

import {useNetwork, useStorage} from "@vueuse/core"
const {isOnline} = useNetwork()

import AiIcon from "../../components/ai/AiIcon.vue"
import {useApiStore} from "../../stores/api"
import {useNotificationsStore} from "../../stores/notifications"
import {useAiEnabled} from "../../composables/useAiEnabled"

import MessageOutline from "vue-material-design-icons/MessageOutline.vue"
import FileDocument from "vue-material-design-icons/FileDocument.vue"
import Slack from "vue-material-design-icons/Slack.vue"
import Github from "vue-material-design-icons/Github.vue"
import Calendar from "vue-material-design-icons/Calendar.vue"
import Star from "vue-material-design-icons/Star.vue"
import BellOutline from "vue-material-design-icons/BellOutline.vue"
import {storageKeys} from "../../utils/constants"

const ContextNews = defineAsyncComponent(() => import("../../components/layout/ContextNews.vue"))
const ContextDocs = defineAsyncComponent(() => import("../../components/docs/ContextDocs.vue"))
const ContextNotifications = defineAsyncComponent(() => import("../../components/layout/ContextNotifications.vue"))
const CopilotChat = defineAsyncComponent(() => import("../../components/ai/copilot/CopilotChat.vue"))

export interface Button {
    title: string;
    icon?: Component;

    component?: Component;
    hasUnreadMarker?: boolean;
    unread?: {readonly value: boolean};
    hidden?: boolean;
    /** Opened programmatically as a stripless panel (never a tab), e.g. the notifications bell. */
    panelOnly?: boolean;

    url?: string;
}

export function useContextButtons() {
    const {t} = useI18n({useScope: "global"})
    const route = useRoute()
    const aiEnabled = useAiEnabled()

    const apiStore = useApiStore()
    const lastNewsReadDate = useStorage<string | null>(storageKeys.LAST_NEWS_READ_DATE, null)
    const newsUnread = computed<boolean>(() => {
        const latestPublicationDate = apiStore.feeds?.[0]?.publicationDate
        if (!latestPublicationDate) {
            return false
        }
        if (!lastNewsReadDate.value) {
            return true
        }
        const lastReadMs = Date.parse(lastNewsReadDate.value)
        const latestMs = Date.parse(latestPublicationDate)
        return Number.isNaN(lastReadMs) || (!Number.isNaN(latestMs) && lastReadMs < latestMs)
    })

    const notificationsStore = useNotificationsStore()
    const notificationsUnread = computed<boolean>(() => notificationsStore.unreadCount > 0)

    const buttons: Record<string, Button> = isOnline.value
        ? {
              ai: {
                  title: t("contextBar.ai"),
                  icon: AiIcon,

                  component: CopilotChat,
                  // The full-page AI Copilot (`/ai`) is the same agent — hide the redundant dock tab there.
                  get hidden() {
                      return !aiEnabled.value || route.name === "ai"
                  },
              },
              news: {
                  title: t("contextBar.news"),
                  icon: MessageOutline,

                  component: ContextNews,
                  hasUnreadMarker: true,
                  unread: newsUnread,
              },
              // NotificationBell.vue (in the top nav bar) is the entry point for this panel and
              // owns the unread badge + badge polling — kept resolvable here (ContextDrawer still
              // needs the component/title for panel content) but hidden from the visible tab strip.
              notifications: {
                  title: t("contextBar.notifications"),
                  icon: BellOutline,
                  component: ContextNotifications,
                  hasUnreadMarker: true,
                  unread: notificationsUnread,
                  hidden: true,
                  panelOnly: true,
              },
              docs: {
                  title: t("contextBar.docs"),
                  icon: FileDocument,

                  component: ContextDocs,
                  hasUnreadMarker: false,
              },
              help: {
                  title: t("contextBar.help"),
                  icon: Slack,

                  url: "https://kestra.io/slack?utm_source=app&utm_medium=referral&utm_campaign=context-bar",
              },
              issue: {
                  title: t("contextBar.issue"),
                  icon: Github,

                  url: "https://github.com/kestra-io/kestra/issues/new/choose",
              },
              demo: {
                  title: t("contextBar.demo"),
                  icon: Calendar,

                  url: "https://kestra.io/demo",
              },
              star: {
                  title: t("contextBar.star"),
                  icon: Star,

                  url: "https://github.com/kestra-io/kestra?utm_source=app&utm_medium=referral&utm_campaign=context-bar",
              },
          }
        : {}

    return {buttons}
}
