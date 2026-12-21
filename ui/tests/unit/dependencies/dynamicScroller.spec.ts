import {afterEach, describe, expect, it} from "vitest";
import {defineComponent, h, nextTick, ref} from "vue";
import {mount} from "@vue/test-utils";
import {DynamicScroller, DynamicScrollerItem} from "vue-virtual-scroller";

// `ui/patches/vue-virtual-scroller+2.0.0-beta.8.patch` makes the scroller tolerate a missing root element.
// Without it, a scroll frame or an items update that lands while `$el` is gone throws
// "Cannot read properties of null (reading 'scrollTop')", which is the error reported on the logs and gantt tabs.

const makeItems = (count: number) => Array.from({length: count}, (_, id) => ({id, message: `line ${id}`}));

type VNodeHolder = {vnode: {el: Element | null}}
type ScrollerInstance = {
    $: VNodeHolder,
    $options: {watch: Record<string, unknown>},
    $refs: {scroller: {$: VNodeHolder, getScroll: () => unknown}},
}

function mountScroller(errors: unknown[]) {
    const items = ref(makeItems(30));
    let scroller: ScrollerInstance | undefined;

    const Parent = defineComponent({
        setup() {
            return () => h(
                DynamicScroller,
                {
                    ref: (instance: unknown) => {
                        if (instance) scroller = instance as ScrollerInstance;
                    },
                    items: items.value,
                    minItemSize: 20,
                    keyField: "id",
                },
                {
                    default: ({item, active}: {item: {id: number, message: string}, active: boolean}) => h(
                        DynamicScrollerItem,
                        {item, active, sizeDependencies: [item.message]},
                        () => h("div", item.message),
                    ),
                },
            );
        },
    });

    const wrapper = mount(Parent, {
        attachTo: document.body,
        global: {config: {errorHandler: (error: unknown) => errors.push(error)}},
    });

    return {items, wrapper, scroller: () => scroller!};
}

const nextFrame = () => new Promise<void>(resolve => requestAnimationFrame(() => resolve()));

describe("DynamicScroller (vue-virtual-scroller)", () => {
    const errors: unknown[] = [];
    const onWindowError = (event: ErrorEvent) => {
        errors.push(event.error);
        event.preventDefault();
    };

    afterEach(() => {
        window.removeEventListener("error", onWindowError);
        errors.length = 0;
    });

    it("keeps working in a normal lifecycle", async () => {
        window.addEventListener("error", onWindowError);
        const {items, wrapper} = mountScroller(errors);
        await nextTick();

        items.value = makeItems(5);
        window.dispatchEvent(new Event("scroll"));
        await nextTick();
        await nextFrame();

        expect(errors).toEqual([]);
        wrapper.unmount();
    });

    it("does not throw when the inner scroller computes its scroll position without a root element", async () => {
        const {wrapper, scroller} = mountScroller(errors);
        await nextTick();

        const inner = scroller().$refs.scroller;
        const root = inner.$.vnode.el;
        inner.$.vnode.el = null;

        let position: unknown;
        const read = () => {
            position = inner.getScroll();
        };
        try {
            expect(read).not.toThrow();
            expect(position).toEqual({start: 0, end: 0});
        } finally {
            inner.$.vnode.el = root;
        }
        wrapper.unmount();
    });

    it("does not throw when the size watcher fires without a root element", async () => {
        const {wrapper, scroller} = mountScroller(errors);
        await nextTick();

        const outer = scroller();
        const root = outer.$.vnode.el;
        outer.$.vnode.el = null;

        const previous = makeItems(3).map(item => ({...item, size: 10}));
        const next = makeItems(3).map(item => ({...item, size: 20}));
        const onItemsWithSize = outer.$options.watch.itemsWithSize as (next: unknown, previous: unknown) => void;

        try {
            expect(() => onItemsWithSize.call(outer, next, previous)).not.toThrow();
        } finally {
            outer.$.vnode.el = root;
        }
        wrapper.unmount();
    });
});
