import type {Meta, StoryFn} from "@storybook/vue3-vite";
import {markRaw} from "vue";
import {expect, waitFor, within} from "storybook/test";
import {vueRouter} from "storybook-vue3-router";
import HomeIcon from "vue-material-design-icons/Home.vue";
import ContentCopy from "vue-material-design-icons/ContentCopy.vue";
import PlayOutline from "vue-material-design-icons/PlayOutline.vue";
import CogOutline from "vue-material-design-icons/CogOutline.vue";
import ChartLineVariant from "vue-material-design-icons/ChartLineVariant.vue";
import ChartBoxOutline from "vue-material-design-icons/ChartBoxOutline.vue";
import ShieldCheckOutline from "vue-material-design-icons/ShieldCheckOutline.vue";
import ServerOutline from "vue-material-design-icons/ServerOutline.vue";
import ShieldLockOutline from "vue-material-design-icons/ShieldLockOutline.vue"
import SideBar from "./SideBar.vue";

export default {
  title: "Layout/SideBar",
  component: SideBar,
  decorators: [
    vueRouter([
      {
          path: "/",
          name: "home",
          component: {template: "<div>home</div>"}
      },
      {
          path: "/welcome",
          name: "welcome",
          component: {template: "<div>welcome</div>"}
      },
      {
        path: "/dashboard",
        name: "dashboard",
        component: {template: "<div>dashboard</div>"}
      },
      {
        path: "/dashboard/:menu",
        name: "dashboard/menu",
        component: {template: "<div>/dashboard sub</div>"}
      },
      {
        path: "/:graball/:menu?",
        name: "graball",
        component: {template: "<div>/dashboard sub</div>"}
      },
    ])
  ]
} as Meta<typeof SideBar>;

// Icon components are cyclic, so the menu stays out of args to keep them serializable.
const menu = [
  {
    title: "Home",
    href: "/",
    icon: {
      element: markRaw(HomeIcon),
      class: "menu-icon"
      },
  },
  {
      title: "Flows",
      href: "/flows",
      icon: {
        element: markRaw(ContentCopy),
        class: "menu-icon"
      },
  },
  {
      title: "Executions",
      href: "/executions",
      icon: {
        element: markRaw(PlayOutline),
        class: "menu-icon"
      },
  },
  {
    title: "Dashboard",
    href: "/dashboard",
    icon: {
      element: markRaw(ChartLineVariant),
      class: "menu-icon"
    },
    child: [
      {
        id: "dashboard-submenu1",
        title: "Submenu 1",
        href: "/dashboard/submenu1",
        icon: {
          element: markRaw(ShieldCheckOutline),
          class: "menu-icon"
        },
      },
      {
        id: "dashboard-submenu2",
        title: "Submenu 2",
        href: "/dashboard/submenu2",
        icon: {
          element: markRaw(ChartBoxOutline),
          class: "menu-icon"
        },
      },
    ],
  },
  {
    title: "Settings",
    href: "/settings",
    icon: {
      element: markRaw(CogOutline),
      class: "menu-icon"
    },
    child: [
      {
        id: "settings-submenu1",
        title: "Submenu 1",
        href: "/settings/submenu1",
        icon: {
          element: markRaw(ShieldLockOutline),
          class: "menu-icon"
        },
      },
      {
        id: "settings-submenu2",
        title: "Submenu 2",
        href: "/settings/submenu2",
        icon: {
          element: markRaw(ServerOutline),
          class: "menu-icon"
        },
      },
    ]
  },
];

const Template: StoryFn<typeof SideBar> = (args) => ({
  setup() {
    return () => <SideBar {...args} menu={menu} />;
  },
});

export const Default = Template.bind({});

export const ContextMenuOnLink = Template.bind({});
ContextMenuOnLink.play = async ({canvasElement}) => {
  const link = within(canvasElement).getByRole("link", {name: /Flows/});

  const event = new MouseEvent("contextmenu", {bubbles: true, cancelable: true});
  link.dispatchEvent(event);

  await expect(event.defaultPrevented).toBe(false);
  await expect(within(document.body).queryByRole("menu")).toBeNull();
};

export const ContextMenuOnSectionTitle = Template.bind({});
ContextMenuOnSectionTitle.play = async ({canvasElement}) => {
  const sectionTitle = within(canvasElement).getByRole("button", {name: /Dashboard/});

  const event = new MouseEvent("contextmenu", {bubbles: true, cancelable: true});
  sectionTitle.dispatchEvent(event);

  await waitFor(() => {
    within(document.body).getByRole("menuitem", {name: /Customize sidebar/});
  });
};

const countedMenu = [
  {
    id: "self-service",
    title: "Self-service",
    defaultCollapsed: false,
    child: [
      {id: "requests", title: "Requests", href: "/dashboard/requests", icon: {element: markRaw(ContentCopy), class: "menu-icon"}},
      {id: "approvals", title: "Approvals", href: "/dashboard/approvals", count: 3, icon: {element: markRaw(ShieldCheckOutline), class: "menu-icon"}},
      {id: "cases", title: "Cases", href: "/dashboard/cases", count: 120, icon: {element: markRaw(ChartBoxOutline), class: "menu-icon"}},
    ],
  },
];

export const ItemCount: StoryFn<typeof SideBar> = (args) => ({
  setup() {
    return () => <SideBar {...args} menu={countedMenu} />;
  },
});
ItemCount.play = async ({canvasElement}) => {
  const canvas = within(canvasElement);

  await expect(within(canvas.getByRole("link", {name: /Approvals/})).getByText("3")).toBeVisible();
  await expect(within(canvas.getByRole("link", {name: /Cases/})).getByText("99+")).toBeVisible();
  await expect(canvas.getByRole("link", {name: /Requests/})).toHaveTextContent(/^Requests$/);
};
