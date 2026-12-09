# UI Design System Guidelines

Scope: this file applies to everything under `ui/`. AI coding agents (Claude Code, Cursor, etc.) load this file automatically when working in this directory; humans should treat it as the source of truth for frontend conventions in Kestra.

The Kestra design system lives at [ui/packages/design-system/](packages/design-system/) and is the **single source of truth** for every visual element of the product — colors, fonts, spacing, buttons, forms, dialogs, tables, charts, and so on. Anything rendered to a user must come from it.

## What this is, in plain terms

Think of the design system as the product's **visual vocabulary**:

- A short list of agreed-upon **colors**, **fonts**, and **spacings** (called *design tokens*).
- A library of pre-built **components** (`KsButton`, `KsTable`, `KsDialog`, …) that already use those tokens.
- A guarantee that anything built from these pieces will look right in **light mode and dark mode**, follow accessibility rules, and stay visually consistent with the rest of Kestra.

If a screen feels "off-brand," looks broken in dark mode, or every page styles the same control differently, it's almost always because someone bypassed the design system. The rules below exist to prevent that.

Under the hood, the design system wraps Element Plus under the `kel` namespace and globally registers every component with a `Ks*` prefix. You should almost never `import` from `element-plus` directly in `ui/src/`.

> **Note on `@kestra-io/ui-libs`:** The codebase may still contain imports from `@kestra-io/ui-libs`, the previous shared component library. That repository is sunsetting — all components have been migrated here into `ui/packages/`. Do not add new imports from `@kestra-io/ui-libs`; use `Ks*` components from the design system instead.

## Golden rules (non-negotiable)

These rules are what keep the UI maintainable as it grows. Treat any deviation as a bug.

**How Kestra looks is decided by the design system; what it does is decided by feature code.** A new visual pattern (a new card treatment, a different spacing rhythm, another status color, a bespoke empty state, a one-off modal layout) counts as a design-system change and belongs in `ui/packages/design-system/`, after a conversation with design. Approximating one inside a feature component is the fastest route to a screen that is fine in the one theme you checked it in and wrong everywhere else. When nothing in the catalogue below covers what you need, raise it as a gap in the design system instead of improvising around it.

1. **Use a `Ks*` component if one exists.** Check the tables below before writing anything custom or importing from `element-plus`. New screens that mix `<el-button>` and `<KsButton>` are a regression.
2. **Colors come from `--ks-*` tokens. Always.** No hex codes, no `rgb(...)`, no Element Plus tokens (`--el-*`), no Bootstrap variables, no SCSS color variables in component code. If the token you need does not exist, talk to design and add it to `ks-theme-light.css` / `ks-theme-dark.css` / `ks-theme-dark-2.css` — do not pick a one-off color.
3. **Typography comes from `KsText` or typography tokens.** Use `<KsText>` (with `size`, `type`, `tag`, `truncated`, `lineClamp`) for body copy. For headings or one-off needs, use the `--ks-font-family-*` and `--ks-font-size-*` tokens; feature code should not redefine them.
4. **No `:deep()` selectors.** Reaching into a child component's internals breaks encapsulation and silently shatters when the design system is upgraded. If you need to style something inside a `Ks*` component, add a prop, a slot, or a CSS variable to the component upstream. `tests/unit/designSystem/deepSelectorGuard.spec.ts` (and its `ui-ee` twin) fails on any new one outside `packages/design-system`; the few left are listed there with their reason.
5. **No SCSS variables (`$...`) in feature components.** Use `var(--ks-*)` CSS custom properties inside `<style>` blocks. SCSS variables don't react to dark mode, can't be overridden at runtime, and bind your component to a specific theme. SCSS variables are only acceptable inside `ui/packages/design-system/` itself, in mixins, or for math at build time.
6. **No magic numbers for theme values.** Spacing, radii, font sizes, and shadows must reference tokens — never `padding: 13px`, never `border-radius: 6px`. For spacing (`padding`/`margin`/`gap`), reach for the `--ks-spacing-*` scale first (`--ks-spacing-1` = 0.25rem, `-2` = 0.5rem, `-3` = 0.75rem, `-4` = 1rem, `-5` = 1.5rem, `-6` = 2rem, `-7` = 2.5rem, `-8` = 3rem, `-10` = 4rem, `-12` = 5rem, `-16` = 6rem; declared in [`ks-tokens.css`](packages/design-system/src/assets/styles/ks-tokens.css)). Only fall back to a raw `rem` value when no token fits — never a hardcoded `px` value (`margin: 0 24px` → `margin: 0 var(--ks-spacing-5)`).
7. **Never override Element Plus classes directly.** Don't write `.el-button { ... }` in feature code. If a `Ks*` component is missing a behavior, extend the component in the design system instead of patching CSS at the call site.
8. **Don't fork — extend.** If a `Ks*` component is *almost* what you need, add a prop or a slot to the component in `ui/packages/design-system/`. Copy-pasting the component into your feature folder is forbidden.
9. **Every new `Ks*` component needs a Storybook story and a unit test.** Stories double as living documentation for design and product reviewers. `tests/unit/designSystem/coverageGuard.spec.ts` fails on a new component that no story or no test mentions. Components older than the rule are listed there as a backlog, and the guard fails as soon as one of them is covered and is still listed.
10. **i18n keys live with the design system component**, not inside feature code, when they belong to the component (e.g. `KsEmpty`, `KsDurationPicker`). Register them via `registerDesignSystemI18n`.
11. **Check that a token exists before using it.** With an invalid `var(--ks-…)` and no fallback, the property is silently inherited instead, so the mistake remains invisible until the computed style is measured. The cases feature was released using `--ks-font-size-medium`, `--ks-font-size-small`, `--ks-radius-2` and `--ks-border-active`, none of which are declared anywhere, and the interval filter's Apply-to row shipped with no visible selection for the same reason (kestra-io/kestra#18777).

    Your editor underlines it: `kestra-tokens/no-undeclared-css-token` (eslint, `@eslint/css`) covers `.css` and plain `<style>` blocks, `kestra-tokens/no-undeclared-ks-token` (eslint) covers `cssVar("--ks-…")` and tokens written inside strings, and `ks/no-undeclared-custom-property` (stylelint) covers the design system's remaining SCSS. All three propose a replacement, and `npm run lint` runs them all. See [scripts/tokens/README.md](scripts/tokens/README.md).
12. **Copying an existing rule is not proof that it is correct.** Older code still breaks some of these rules, and where a guard spec has an `ALLOWED` map, it lists what is left, file by file, with its reason. Treat those entries as debt rather than as precedent: don't add more, and clean up the ones in the component you are already editing.
13. **Bootstrap is gone; don't use its utility classes.** Write layout and spacing as scoped CSS with `--ks-*` tokens. `tests/unit/designSystem/bootstrapGuard.spec.ts` fails on any Bootstrap utility class and on any `--kbs-*` variable.
14. **Fix what a rule reports; don't silence it.** `src` and `packages/topology/src` hold zero inline suppressions: `tests/unit/designSystem/suppressionGuard.spec.ts` fails on any `eslint-disable`, `oxlint-disable`, `stylelint-disable`, `@ts-ignore`, `@ts-nocheck`, `@ts-expect-error` or `design-system-disable-*` there. A real exception lives in central config, scoped to its file, where review sees it: a `files` override in `eslint.config.js` or `.oxlintrc.json`, or the guard spec's `ALLOWED` map with its reason (`colorGuard.spec.ts` for artwork colours). A package that ships no types gets a declaration in a `src/*.d.ts` file.

## Best practices for keeping the design system healthy

A design system rots fast if it's treated as a one-time deliverable. Apply these rules every time you touch UI code or review a UI PR.

### Before you write code

- Search the component tables and Storybook first. The most common waste in this codebase is rebuilding something that already exists.
- If you can't find what you need, ask: is this a *missing component* (fix it in the DS) or a *missing prop on an existing component* (extend the DS)? Almost never the answer "build it locally."
- For anything visible to a user, check both light and dark mode in Storybook before merging.

### While you write code

- Build screens by *composing* `Ks*` components. A new feature should read like a list of design-system blocks plus business logic — not a wall of custom CSS.
- Keep the style **inside** the SFC. `<style scoped src="./x.css">` is valid and `scoped` still applies, but an external file separates the CSS from the markup it describes for no gain, and it is one more file to open. Block order is `template`, `script`, `style`, enforced by `vue/block-order` in `ui/eslint.config.js`.
- Write styles as plain CSS: no `lang="scss"` and no new `.scss` file outside `packages/design-system/` (kestra-io/kestra#21346). Native nesting works with `scoped`, but start a nested selector with `&` (`& :deep(.x)`, `& > *`), or Vue puts `[data-v-*]` on the nested part instead of the parent.
- Keep `<style>` blocks small. If a component file has more than ~50 lines of CSS, you probably need a new prop, a new slot, or a new `Ks*` component.
- Prefer `scoped` styles and rely on design tokens for theming. If you find yourself writing `:deep(.el-...)`, stop — it's a signal the design system needs to expose something.
- Write each CSS class selector as a full literal — never construct it with SCSS `&` nesting (`&__row`, `&--active`). Constructed selectors can't be found by search and devtools can't jump from a class to its rule. With `scoped` styles, BEM-style namespacing is redundant anyway: use flat, hyphenated names (`.label-input-row`, not `.label-input { &__row }`).
- Use semantic tokens, not raw colors. `var(--ks-text-link)` communicates intent; `var(--ks-text-blue-500)` does not exist for a reason.
- Co-locate component-specific tokens (e.g. `--ks-card-shadow`) in the component's SCSS, but always derive them from semantic tokens.

### When extending the design system

- Component styles are plain CSS. A component that needs Element Plus's base styles keeps them in a `<style lang="scss">` block holding only the `el-ns` and `theme-chalk` `@use` lines, placed before the plain `<style>` with its own rules, so each published component entry still ships its chalk CSS. Palette colours are `var(--ks-<family>-<step>)`, not `palette.$base-*`.
- Don't write one rule per variant. When the tokens follow the variant's name (`--ks-status-<status>`), bind them with `v-bind()` and add a test that every name has its token, since the token lint cannot see a built name (`KsExecutionStatus`, `KsAlert`). When they don't, keep a typed table of `var(--ks-*)` strings in the component's `<script>`, where `kestra-tokens/no-undeclared-ks-token` still checks them, and bind that (`KsTag`, `KsButton`).
- A control Element Plus positions absolutely (an alert's close button, a textarea's word count) gets room reserved for it, and the story combining it with neighbouring content asserts in `play` that their boxes do not overlap. `KsAlert`'s `#action` button sat under its close button while the story rendered exactly that pair without checking it.
- Only expose props that are actually used somewhere in the codebase. Speculative props rot.
- Mirror Element Plus prop names where possible — predictability is a feature.
- Type a wrapper's props by extending the Element Plus interface (`interface KsInputProps extends Omit<InputProps, "modelValue">`) instead of copying them, and forward them with `usePassedProps`: Vue casts an omitted boolean to `false`, which would override defaults such as `validateEvent` or `teleported`. A default the wrapper sets in `withDefaults` was not passed, so bind it explicitly (`KsTag`'s `:effect`). Omit the `on*` keys some interfaces declare (`PopoverProps`): declared as props, they stop reaching the parent as listeners. In a `generic` wrapper, write the props as a local `type` alias, since an interface there cannot be exported and breaks declaration emit.
- When Element Plus has no props interface, only a `*PropsPublic` type or a runtime object (`ExtractPublicPropTypes<typeof dropdownProps>`), put it in the `@vue-ignore` part below with the HTML attributes, so callers are checked and the props still reach Element Plus through `$attrs`.
- Type the HTML attributes a wrapper forwards through `$attrs` with a `@vue-ignore` intersection, `defineProps<KsButtonProps & /* @vue-ignore */ Omit<NativeAttributes<ButtonHTMLAttributes>, keyof KsButtonProps>>()`: the type check still covers every attribute a caller passes, while the compiler leaves them out of the runtime props so they stay in `$attrs`. `NativeAttributes` drops Vue's `on*` listener types, which would otherwise retype the wrapper's own events (`@change` receiving an `Event`). The type cannot see whether the template forwards them, so `htmlAttributes.test.ts` mounts each such wrapper and checks the attributes reach the DOM; add new wrappers to it.
- Pass `v-bind="$attrs"` and forward slots so wrappers don't trap consumer extension points.
- Add the new component or prop to the relevant table in this file, plus a Storybook story and a unit test, in the same PR.
- Document tokens in code comments next to where they're declared in `ks-theme-*.css`. The `scripts/generate-palette.mjs` file is auto-generated — don't hand-edit it.

### When reviewing a UI PR

Reject (or ask to fix) anything that:

- Imports from `element-plus` directly into `ui/src/`.
- Uses a hex code, `rgb(...)`, `--el-*`, or `--bs-*` for color.
- Uses `:deep()` to reach into a `Ks*` or `el-*` component.
- Hardcodes pixel values for padding, margin, radii, font sizes, or shadows.
- Adds a CSS class that overrides `.el-...` selectors.
- Duplicates a component that already exists in the design system.
- Adds a `Ks*` component without a Storybook story or test.
- Mounts `KsDataTable` without binding `:currentPage` / `:pageSize` (or `v-model:currentPage` / `v-model:pageSize`) — pagination is controlled; see "Data tables & pagination state".
- Watches a `computed` that returns a fresh object (spread / `{...}`) with `{deep: true}` — that fires on every dependency change regardless of content. See "The deep-watch / computed-spread trap".
- Adds a modal/drawer where the user enters data without guarding accidental dismissal — see "Unsaved input in modals (discard guard)".

### Accessibility

- Every icon-only `KsIconButton` must have an accessible label (`aria-label` or `title`). Screen readers do not see the icon glyph.
- Never convey state with color alone — pair status colors with an icon (`KsExecutionStatus` already does this) or a text label.
- Use semantic HTML inside slots: real `<button>`, `<a>`, `<label>`, headings in document order. Don't fake interactivity with `<div @click>`.
- `KsDialog`, `KsDrawer`, `KsPopover` already manage focus trap and `Escape`-to-close — don't reimplement these in feature code.
- Keep tab order logical; rely on the DOM order rather than `tabindex` hacks.
- Color contrast comes for free as long as you use `--ks-text-*` against `--ks-background-*` pairings. If you mix-and-match, verify with the browser inspector.

### Internationalization

- No hardcoded user-facing strings. Always go through i18n.
- **In `<template>`, always use the global `$t(...)`** — never the `t` from `useI18n()`. Only call `useI18n()` (`const {t} = useI18n()`) when you need `t` in `<script>` (computed labels, toasts, etc.); if a component needs i18n **only** in its template, use `$t` and don't import `useI18n` at all.
- Pass plurals and interpolation as named arguments to `$t(...)`, never string-concatenate.
- English copy follows three rules: sentence case for labels, buttons and titles ("Create flow", proper nouns and acronyms keep their capitals), one glossary spelling per term ("ID", "Export to CSV", "timezone"), and no trailing ellipsis in a placeholder ("Search triggers"). `tests/unit/designSystem/copyGuard.spec.ts` checks `src/translations/en.json` and prints the key, the value and the rule; a key that names another UI element by its label goes in its `ALLOWED` list with the reason. Edit only `en.json`: the PR's translations job regenerates the other locales.
- A string that embeds markup or a component (`<code>`, `router-link`, `KsId`) renders through `<i18n-t keypath="..." tag="span" scope="global">` (vue-i18n's component interpolation, registered globally, so there is nothing to import; `scope="global"` names the scope every message lives in, or the component looks for a local one up the tree and warns; `kestra-i18n/i18n-t-scope` fails a tag without it and `npm run lint` adds it), with one named slot per placeholder: `Mark as {status}` becomes `<template #status><code>{{ item.code }}</code></template>`. Keep the markup out of the translation, so no `v-html` and no `escapeHtml` are needed, and translators can reorder the placeholders.
- `splitTranslation(t, key, slot)` and markup passed as a named argument to `v-html` are older patterns for the same job. Don't add new uses; move a string to `<i18n-t>` when you touch it.
- Format dates and times via `dateUtils` (which respects `TIMEZONE_STORAGE_KEY` and `DATE_FORMAT_STORAGE_KEY`); format durations via `durationUtils.humanDuration()`. Don't reach for `Intl.DateTimeFormat` directly. `tests/unit/dateFormatGuard.spec.ts` (and its `ui-ee` twin) fails on `dayjs(...).format(`, `toLocaleString()` on a `Date`, and `Intl.DateTimeFormat` in `src/`; a file that serializes a date rather than displaying it goes in its `ALLOWED` list with the reason.
- Date arithmetic goes through the `dayjs` re-exported by the design system. `dayjs` objects are **immutable**, so `d.add(1, "day")` returns a new instance and mutating idioms (`cursor.add(...)` in a loop) silently no-op — reassign instead. Parse untrusted input with `dateUtils.parseIso()`: bare `dayjs()` happily reads an epoch number or a bare year as a date.
- Strings owned by a `Ks*` component live in the design system's locale files and are registered via `registerDesignSystemI18n`. Strings owned by a feature live in that feature's locale files.

### Loading, empty, and error states

Every async surface must render all four states. "Happy path only" is a bug.

- **Loading:** `KsSkeleton` for content placeholders; `vKsLoading` directive for sections that already have layout; `KsLoading` component for full-page or container-level spinners.
- **Empty:** `KsNoData` with an action next to it where possible — never a blank screen. A page-level empty state with its own illustration uses `KsEmptyState`.
- **Error:** `KsAlert type="error"` with retry affordance, or `KsMessage` for transient errors.
- **Success / data:** the actual content.

### Data tables & pagination state

`KsDataTable` is a **fully controlled component** for pagination. `props.currentPage` and `props.pageSize` are the single source of truth — the component holds no internal page mirror. The parent owns the state, binds it (URL or local ref), and the component reacts.

**The contract:**

- Bind `:currentPage` / `:pageSize` (one-way) OR use `v-model:currentPage` / `v-model:pageSize` (two-way).
- Listen to `@page-changed` (or rely on `@update:currentPage`/`@update:pageSize` via v-model) and propagate the change to the bound state — typically a `router.push({...route.query, page: String(page), size: String(size)})`.
- The component watches `[currentPage, pageSize]` and re-fires `loadData` automatically when either prop changes. Do **not** call `dataTable.reload()` from the parent in response to a page click — the prop change handles it.
- `resetAndReload()` emits `update:currentPage(1)` and `page-changed`; if the page was already 1 it just reloads. Useful from a filter-change watcher to bounce back to page 1 + re-fetch.
- When a column's `prop` is not the backend sort key (e.g. `auditLog.detail.resourceType` vs `detail.resourceType`), pass `:sortKeyMapper` (`(key: string) => string`); a sort click reloads immediately with the raw column prop otherwise, and the backend rejects it with a 422.

**URL-driven pattern** — the default for top-level list pages (Logs, Flows, Executions, KV, Secrets, Triggers, FlowsSearch, Blueprints):

```vue
<KsDataTable
    :loadData="loadData"
    :currentPage="urlPage"
    :pageSize="urlSize"
    :total="store.total"
    @page-changed="({page, size}) => router.push({query: {...route.query, page: String(page), size: String(size)}})"
/>

<script setup>
const urlPage = computed(() => Number(route.query.page) || 1)
const urlSize = computed(() => Number(route.query.size) || 25)
</script>
```

**Local-state pattern** — for embedded tables that should not appear in the URL (MetricsTable, side-panel views):

```vue
<KsDataTable
    v-model:currentPage="currentPage"
    v-model:pageSize="pageSize"
    :loadData="loadData"
    :total="..."
/>

<script setup>
const currentPage = ref(1)
const pageSize = ref(25)
</script>
```

**Never** maintain a separate `internalPage` / `pageNumber` ref *and* bind the prop to a different value — that re-introduces the drift bug (URL says page 2, UI shows page 1) that this contract exists to prevent.

**Defaults that land in the URL after mount** — a page whose filter defaults are written by a `router.replace` (e.g. the Logs page's default level, via `useRouteFilterPolicy`) must gate its first `loadData` on `isRouteSettled`. `KsDataTable` loads on mount, so without the gate the page fires a request for the bare query, throws that result away when the defaults arrive, and leaves the two responses racing each other. Gating means the query change is what triggers the first load, so also handle the navigation never landing: `isRouteSettled` gives up after a timeout, and the page must reload when it does — otherwise the list stays empty for good, with no request in flight and nothing to retry it.

**Stores that back a filterable list** must ignore superseded responses: keep a sequence number per search and drop a response whose sequence is no longer the newest (see `stores/logs.ts`). Otherwise the response that happens to land last wins and the list can show results for filters the user already left — or nothing at all, when the stale search matched nothing.

### The deep-watch / computed-spread trap

A `computed` that returns a fresh object (via spread or `{...}`) returns a new reference on every evaluation. Watching it with `{deep: true}` does **not** add structural equality — `deep: true` enables deep dependency tracking; the equality check at the top is still `Object.is`. The callback therefore fires on every dependency change, even when the content is unchanged.

This was the root cause of the logs pagination bug: the watcher reset the page to 1 on every `route.query` mutation, including page-only updates from the user clicking the pagination itself.

**Don't:**

```ts
const filterQuery = computed(() => {
    const {page: _p, size: _s, sort: _so, ...filters} = route.query
    return filters  // new object reference on every route.query change
})
watch(filterQuery, () => dataTable.value?.resetAndReload(), {deep: true})
// Fires on every route.query change — page clicks, sort clicks, anything —
// and bounces the user back to page 1.
```

**Do:**

```ts
const filterQueryKey = computed(() => {
    const {page: _p, size: _s, sort: _so, ...filters} = route.query
    return JSON.stringify(filters)  // stable string — same content, same value
})
watch(filterQueryKey, () => dataTable.value?.resetAndReload())
// Fires only when filter content actually changes.
```

The general rule: **if you find yourself reaching for `{deep: true}` on a computed source, the source should probably return a primitive (string / number) instead of an object.** Strings compare by value; references compare by identity. Picking the right primitive is the fix.

### Router guards and `initApp`

Guards are wired through `initApp`, and three things about that are easy to get wrong.

**Register before the router installs.** `app.use(router)` starts the first navigation, and `vue-router` reads `beforeGuards.list()` once that navigation reaches its guard phase. A guard registered synchronously after `app.use(router)` is still picked up; one registered after an `await` is not, and `initApp` awaits i18n and the moment locale between installing the router and returning. A guard added in `initApp(...).then(...)` therefore misses the first navigation, which on a cold load is the only navigation there is. Pass it through the `guards` argument instead.

`afterEach` is in the same window, for a less obvious reason: `afterGuards.list()` is read when a navigation *finishes*, and the first navigation can finish while `initApp` is still awaiting. An `afterEach` registered after those awaits therefore never sees it either, which silently costs anything keyed on the first navigation (`eventsRouter` attributes the landing page to `document.referrer` on exactly that hop).

**A guard's arity decides how `vue-router` reads it.** `initApp` registers guards as `guards.beforeEach.bind(null, router)`, so a `(router, to, from)` guard arrives bound with `length` 2 and stays in return-value mode, where returning a route object redirects. Add a fourth parameter and the bound length becomes 3, which flips `vue-router` into `next()`-callback mode: the returned redirect is ignored and the navigation hangs with no error. Keep guards at `(router, to, from)`.

**There is one `beforeEach` slot.** OSS spends it on `tenantGuard` and can only do so because its auth guard is a `beforeResolve`; EE spends it on `authGuard`. A second `beforeEach` has to be composed into the existing one, or `initApp` has to grow to accept a list, rather than being registered afterwards, since "afterwards" is exactly the case that misses the first navigation.

### Session loss and an unreachable server

A 401 on a logged-out session opens `ReauthDialog` through `requestReauth(signIn)` and replays the failed request once the user signs in, so the page and its unsaved state survive; the edition supplies its own `signIn` from `onUnauthorized`. A request that fails without a response (or behind a 502/503/504) raises `ServerUnreachableBanner`, which clears on the next response. Don't add per-page handling for either, and don't clear `unsavedChange` before the user has chosen to leave. The native basic-auth dialog is suppressed for fetch and XHR only: `EventSource` cannot set headers and relies on `Sec-Fetch-Dest`, which browsers send only over HTTPS or localhost, so on plain HTTP its streams can still open the dialog.

### Unsaved input in modals (discard guard)

Any modal/drawer where the user **enters data** must not silently lose it on an accidental dismissal. `KsDialog` and `KsDrawer` take a `dirty` prop and ask for confirmation themselves; never reimplement the confirm-before-discard logic per modal.

```vue
<KsDialog v-model="visible" :dirty="isDirty" ... />
<KsDrawer  v-model="visible" :dirty="isDirty" ... />
```

```ts
// isDirty: true when there is unsaved input worth a prompt, usually a comparison against a snapshot taken on open
const baseline = ref("")
const isDirty = computed(() => JSON.stringify(form.value) !== baseline.value)
```

`dirtyMessage` replaces the default confirmation text when the discarded thing is not a form (`TriggerFlow.vue` uses it for an unsubmitted execution). When the close also has to run cleanup, keep `:beforeClose="(done) => { reset(); done() }"` next to `:dirty`: the confirmation runs first, `beforeClose` only once the user agreed. The composable behind the prop, `useDiscardGuard(isDirty, {message?})` from `@kestra-io/design-system`, stays available for closes that do not go through a `Ks*` container.

Rules:
- **Guard only *accidental* close paths** — overlay click, `Escape`, the `X`. These all go through `beforeClose`. Explicit **Cancel / Save** buttons set `v-model = false` directly and **must not** be guarded (the user already expressed intent; a prompt there is friction). Note: a programmatic `v-model = false` does **not** trigger `beforeClose` (Element Plus only calls it for user-initiated closes), which is exactly why Cancel/Save bypass it.
- **`isDirty` is per-modal.** Compare current input against a baseline captured on open (`JSON.stringify` snapshot), or "any meaningful input"; **ignore empty rows** (e.g. a blank label/tag row is not dirty). Reset dirty-relevant state on open so a reopen starts clean.
- **`KsDialog` and `KsDrawer` both expose `dirty` and a `beforeClose` prop** with signature `(done) => void` — call `done()` to proceed with closing. (Element Plus's `ElDrawer.beforeClose` is a prop, not an event; `KsDrawer` forwards it.)
- **Don't guard** read-only viewers, action/confirmation dialogs, or ephemeral forms that reset on every open.

### Icons

- All icons come from [`vue-material-design-icons`](https://github.com/robcresswell/vue-material-design-icons) via `<KsIcon>` (or `<KsIconButton>` for clickable icons).
- Never inline raw SVG, font-icon classes, or emoji as UI state. If a needed icon is missing, propose adding it to the DS rather than dropping an SVG into a feature folder.
- Put the icon component in `KsIcon`'s default slot (`<KsIcon><InformationOutline /></KsIcon>`); `KsIcon` has no `name` prop. Size and color come from props or the surrounding token context — don't override with inline `style`.
- **One icon per action, in OSS and EE alike.** Before picking an icon for an action (delete, edit, save, run, import…), follow the pattern already used for that action in the codebase: the icon most places use for it, not a variant of it.
- **Two file-type icon sets coexist on purpose, so don't merge them.** `fileUtils.fileIcon()` (behind `KsFileTag`) maps an extension to a monochrome `vue-material-design-icons` component, which inherits `--ks-icon-*` and so recolors per theme and per tag variant. `ui/src/components/utils/icons/Type.vue` renders the colored `material-file-icons` SVGs for the namespace file explorer, where the brand colors are the point. That package is a `ui/` dependency the design system does not have, and it bakes its colors into a base64 `<img>` that no token can reach, so it cannot be used from a `Ks*` component.

### Performance

- Lazy-load heavy surfaces: `KsEchart`, `KsLine`, `KsBar`, `KsPie`, `KsGraph`, `KsMarkdown`, code-editor surfaces. Use `defineAsyncComponent` or route-level code splitting.
- Prefer `v-show` for frequent toggles (tabs, filters), `v-if` for rare/heavy mounts (modals, big tables).
- Pass stable `key` props in lists. Avoid index-based keys when items have IDs.
- Don't render giant tables without `KsDataTable`'s pagination/virtualization — server-side paging is the default for anything that can grow.
- Watch out for `watch(..., { deep: true })` and `computed` with object identity — they often re-run more than you expect.

### Types

**A prop or event the component does not declare is a type error.** `@vue/content-mapper` always reports both, with `data-*` and `aria-*` accepted everywhere and native `click`/`keydown` typed for every component in the design system's `utils/nativeListeners.ts`. When `tsc` rejects a prop, it is either dead (remove it) or forwarded through `$attrs` without a type (type it, as in "When extending the design system"). A library component missing a prop it forwards gets a typed re-export, like `DynamicScroller` below.

**Keep `v-model`; fit the bound state to the child's model type.** When the model type rejects a binding (`undefined` from a cleared field, a wider union), widen the parent's ref (`ref<number | undefined>(0)`, read with `?? 0`) instead of splitting it into `:modelValue` + `@update:modelValue` with a conversion. Only a wrapper's binding to the Element Plus component it wraps stays split, since widening the wrapper's model would break every caller's `v-model` (`KsCheckbox`).

**`typescript` is 7.1, whose root export is only `{version}`.** Tools still on the TS 6 compiler API (typescript-eslint, `vue/compiler-sfc`, hey-api, Storybook docgen) get `@typescript/typescript6` through `scripts/typescript6.mjs` and `scripts/vue-sfc-typescript6.mjs`. That package installs TS 6 under the name `@typescript/old`, which npm would hoist and let win `node_modules/.bin/tsc`. The root devDependency `"@typescript/old": "npm:typescript@7.1…"` only takes that name, so TS 6 nests under `@typescript/typescript6` and `.bin/tsc` stays TS 7: keep it on the same version as `typescript`, never 6, and drop it with `@typescript/typescript6` and both scripts once those tools support TS 7.

**Import `DynamicScroller` from `src/utils/virtualScroller.ts`**, not from `vue-virtual-scroller`. `no-restricted-imports` rejects the direct import. Its 3.0.5 types (the latest) leave out what it forwards to `RecycleScroller` (`buffer`, `prerender`, `emitUpdate`, `updateInterval`, HTML attributes), and the re-export adds them.

**Never write `any`.** TypeScript stops checking a value the moment it is typed `any`, so a typo or a renamed field is found by whoever opens the page instead of by the compiler. The rule covers every spelling: `(row: any)`, `x as any`, `any[]`, `Record<string, any>`, in the `<script>` block and in template expressions alike.

Where the type comes from, in this order:

1. **Data from the backend: `kestra-sdk`.** It is generated from our OpenAPI spec, so the type already exists and stays in step with the API. `import type {Execution} from "@kestra-io/kestra-sdk"`.
2. **Data from a library** (vue-router, element-plus, monaco, echarts, the DOM): the library's own types. When a package ships none, add a `declare module` file next to `src/material-icons.d.ts` rather than reaching for `any`.
3. **An interface the app already has.** Search for one before writing another.
4. **A new interface**, only when none of the above fit.

For a value whose shape really is not known yet, `unknown` with a narrowing check is the honest escape hatch. `any` is not.

**A package with no types?** Give it a small `.d.ts` shim next to `src/material-icons.d.ts`.

**MANDATORY - no explicit `any`.** Type the value, or use `unknown` and narrow it. `npm run check:ts-any` counts every explicit `any`, oxlint for the `<script>` block and the Vue compiler for template expressions, and fails on a single one. The same check runs on every PR, as `Npm - check ts-any`. When you cannot type a value, stop, leave the check red and say in the PR which value defeated you and why, so a maintainer can decide.

### Testing UI

- Unit tests with **Vitest** + `@vue/test-utils`, and Storybook stories, live next to the file they cover: `src/components/logs/Foo.vue` has `Foo.spec.ts` and `Foo.stories.ts` beside it. A spec or story about one aspect of a file is named `<file>.<focus>` (`Foo.download.spec.ts`, `flow.draftSave.spec.ts`) so it sorts next to its subject; one that exercises several modules together keeps a descriptive name in their folder (`entityLoadRace.spec.ts`). `tests/unit/` keeps only the setup, the shared helpers (`i18nMount.ts`) and the repo-wide guards; `tests/storybook/` keeps only shared fixtures and the stories with no single source file. The `design-system` and `topology` packages follow the same rule with `*.test.ts`, their `tests/` keeping only setup and helpers. `tests/unit/specLocationGuard.spec.ts` fails on a spec or story left in any of these `tests/` folders for a file that exists in `src/`. Playwright specs stay in the `e2e/` package: they exercise the running app, not one source file.
- Mount through `i18nMount` or `i18nShallowMount` rather than calling `mount` with your own `createI18n`. Pass `messages` for the keys the spec asserts on, or `locales: en` when it needs the real `en.json`; with neither, `t("key")` renders the key. Missing-key warnings are off in both helpers, so a spec asserting on raw keys stays quiet. Two copies exist and behave the same: specs under `src/`, `tests/unit/` and `packages/topology/src/` import `tests/unit/i18nMount.ts`, and design-system specs import `packages/design-system/tests/units/i18nMount.ts`. Both install the design system, as the app does at bootstrap, so a mounted `Ks*` component resolves instead of warning; a spec that mocks `@kestra-io/design-system` away has to keep a `default` export for that install, such as `default: {install: () => {}}`. Only a spec that never mounts anything, such as one testing pluralisation on the instance itself, builds its own i18n.
- `i18nMount` also installs a fresh `memoryRouter()` (`tests/unit/memoryRouter.ts`), so `useRoute()` / `useRouter()` resolve instead of warning; a spec that asserts on navigation passes its own router in `global.plugins`, which replaces the default, or mocks `vue-router`. A router already in test-utils' global `config.global.plugins` (ui-ee's setup installs one) also replaces it. A spec mounting with plain `mount` passes `memoryRouter()` itself. A spec that creates a store outside a component activates `routedPinia()` from the same file instead of a bare `createPinia()`, so a store calling `useRoute()` at setup resolves it there too.
- A spec that mounts a no-code field (`TaskObject`, `TaskObjectField`, `TaskArray`, `Add`, `TaskEdit`) ends with `afterAll(() => taskComponentsReady())` from `useBlockComponent.ts`: the block components are imported on mount, and with `isolate: false` an import still in flight when the file ends is reported as an `EnvironmentTeardownError` for the whole run.
- A component passed inside `props` (a tab's `component`, an `icon`) is wrapped in `markRaw`: test-utils makes the props object reactive, and Vue warns about a component that was made reactive on every render.
- A lazy `Ks*` component (`KsEditor`, `KsMarkdown`, the charts) is stubbed with a template, `KsEditor: {template: "<div />"}`, not with `true`: test-utils imports an async component to build a `true` stub, so Monaco loads anyway and the setup's `afterEach` waits for it, past the hook timeout on a busy CI runner.
- Check a spec's console with `npx vitest run --project=unit --silent=false <file>`. Vitest picks a minimal reporter in agent and non-interactive shells that hides the output of passing tests, so a warning CI prints can be invisible locally.
- A test that exercises a failure path the code reports with `console.error` stubs it (`vi.spyOn(console, "error").mockImplementation(() => {})`) and restores it, and ideally asserts on the call; output from a passing test is noise that hides the warning worth reading.
- A spy on a timer global (`vi.spyOn(globalThis, "setInterval")`) taken under fake timers is restored before them: `afterEach(() => { vi.restoreAllMocks(); vi.useRealTimers() })`. Vitest's end-of-file `restoreAllMocks()` otherwise puts back the dead fake clock, so `requestAnimationFrame` stops firing for every later file in the worker (kestra-io/kestra#22943).
- Use `data-test="..."` selectors for E2E tests with **Playwright**. Never select on `.el-*` or `.ks-*` class names — those are not stable contracts and will break on Element Plus / DS upgrades.
- Name a `data-test` `<component>-<what it does>` in kebab-case, for example `kv-delete` or `executions-restart-cancel`. Describe the action, not the markup or the variable behind it: no `-2` suffix, no `is-open` or `visible`. Keep it under 50 characters, without repeating the translation key. A name belongs to one component, and an Enterprise override uses the same names as the component it replaces. When callers name a component themselves, leave its root element unnamed, because the caller's attribute replaces the root's.
- Storybook stories cover: each variant prop, dark mode, edge cases (empty content, very long text, error state). A `*.stories.ts` file with one default story is not enough.
- The storybook project runs every story file in one shared iframe (`isolate: false`), since a fresh iframe per file crashed Chromium on CI. API data for a story goes through `mockStoryApiRoutes()` from `.storybook/apiMock.ts`, never `vi.mock()` (eslint rejects it in a story file), and an error thrown while a story renders fails that story. Wait for what a click opens (`findBy*`, `waitFor`) instead of relying on a fresh iframe being slow enough. Each story starts with empty `localStorage` and `sessionStorage`, so a story that needs a saved preference (a panel layout, an editor mode) writes it in its own `beforeEach`, decorator or `setup()`.
- Visual regressions caught in Storybook are cheaper to fix than caught in production.
- A test only earns its place when it can fail for a reason a reviewer would care about. Don't test that a prop is passed through, that a computed returns its own input, or that a `Ks*` component renders: the template is only restated by those assertions, and they are broken by every refactor. Delete a Vitest test once a story covers the same behavior, and say so in the PR description.

### Checking a frontend change before pushing

```bash
npm run check:types && npm run test:unit && npm run lint
```

For a user-visible change, `npm run evidence -- --label <name> /flows /executions` signs in to a running UI (`E2E_BASE_URL`, `E2E_USERNAME`, `E2E_PASSWORD`) and writes a screenshot and a Playwright trace per route in light and dark, plus a `report.json` of console errors, under `.evidence/<name>/`.

`npm run lint` is not optional. Without it, one PR comment per eslint violation is posted by reviewdog (missing trailing commas, mostly) and the human review is buried underneath them.

`npm run check:ts-any` fails on any explicit `any`, so type the value or use `unknown` and narrow it.

Colour is gated automatically. `tests/unit/designSystem/colorGuard.spec.ts` fails on any hex, `rgb()`, `hsl()`, `oklch()`, `--el-*`, `--bs-*`, SCSS colour variable or bare keyword colour reaching a colour property anywhere under `ui/src` and `ui/packages/topology/src`, skipping `*.spec.ts`, `*.test.ts` and `*.stories.ts`, and prints `path:line (colours)` for every offending line. It runs with `npm run test:unit` and on every PR. Replace what it reports with a `--ks-*` token, a `Ks*` prop, or a change in the design system.

An exception is for artwork whose colours **are** the asset (a brand mark, a third-party logo) rather than a themed surface, and nothing else: a hardcoded colour that a token could carry is a bug. It goes in the `ALLOWED` map of `colorGuard.spec.ts` with its reason and its number of lines, never as an inline comment (rule 14). A generated file the design system already checks goes in its `GENERATED` map.

The guard reads `.vue`, `.scss`, `.css`, `.ts` and `.js`; in a `.vue` file it reads `<style>` blocks plus `fill=` / `stroke=` attributes, and in a script it reads a hex under a colour-named key (`colorHex: "#…"`).

`:deep()` is gated by `deepSelectorGuard.spec.ts`, but spacing and radii are not, so still read your own diff for those:

```bash
git diff -U0 develop... -- '*.vue' '*.scss' \
  | grep -nE '^\+.*(:deep\(|(padding|margin|gap|border-radius|font-size)[[:space:]]*:[[:space:]]*[0-9]+px)'
```

For a user-visible change, also check it in light **and** dark mode, and attach a screenshot to the PR.

### Deprecation contract

When retiring a `Ks*` component, prop, or token:

1. Mark with a `@deprecated` JSDoc tag *and* a one-line replacement path: `@deprecated since 0.x — use <KsNewThing> instead`.
2. Keep it working for at least one minor release; add a `console.warn` in dev mode if the cost is reasonable.
3. Migrate all callers in the same release where feasible — don't leave half-migrations.
4. Only delete after the deprecation window. A silent removal breaks downstream EE / plugin code.

## Anti-patterns (do not write these)

```vue
<!-- Wrong: raw element-plus, hex color, :deep, SCSS variable in feature code -->
<template>
    <el-button class="my-btn">Save</el-button>
</template>
<style lang="scss" scoped>
    .my-btn {
        background: #8405ff;
        font-size: $font-size-md;
    }
    :deep(.el-button__text) { color: white; }
</style>
```

```vue
<!-- Right: Ks component, semantic tokens, no deep selector, i18n -->
<template>
    <KsButton type="primary">{{ t("save") }}</KsButton>
</template>
<style scoped>
    /* Almost always: no custom CSS is needed at all. */
</style>
```

If your `<style>` block needs to exist:

```css
/* Right: --ks-* tokens, no SCSS vars in feature code, no :deep */
.my-feature {
    background: var(--ks-bg-surface);
    color: var(--ks-text-primary);
    border: 1px solid var(--ks-border-default);
}
```

## Components

### Basic / Layout

| Component | Purpose |
|-----------|---------|
| `KsButton` / `KsButtonGroup` | Primary action button and grouped buttons; `--ks-button-content-width` stretches the content (default `auto`); `block` stretches the button to its container's width; renders as a link with `tag="a"` + `href` / `target` / `rel`, or `:tag="RouterLink"` + `to` and `replace`; `--ks-button-adjacent-margin` sets the gap Element Plus puts before a button that follows another (default 12px); `--ks-button-link-color` colours a `link` button at rest |
| `KsIcon` / `KsIconButton` | Material Design icon display (the icon component goes in the default slot); icon-only button (always with `aria-label`), which takes `KsButton`'s `type`; `--ks-icon-button-color` sets the glyph colour at rest; a material icon's drawn size is `--ks-icon-glyph-size` and its box `--ks-icon-box-size` (both 1rem), set on the icon or an ancestor |
| `KsLink` | Styled hyperlink |
| `KsText` | Typography wrapper — preferred over raw `<span>` / `<p>` for theme-aware text; `type="secondary"` for muted text |
| `KsScrollbar` | Custom-styled scrollbar wrapper |
| `KsContainer` / `KsHeader` / `KsMain` | Page layout shell |
| `KsSettingsPage` / `KsSettingsSection` / `KsSettingRow` | Settings form layout: a centred column up to 600px wide, a section per `heading` over a flush card, and a row per setting with its `label` and `description` (or `#description` slot) on the left and the control on the right; `required` puts an asterisk before the label, `stacked` puts the control under it at full width |
| `KsRow` / `KsCol` | Responsive grid |
| `KsSplitter` / `KsSplitterPanel` | Resizable split-pane layout; set on the splitter, `--ks-splitter-panel-bg` paints the panels, `--ks-splitter-panel-display` / `--ks-splitter-panel-rows` lay them out, and `--ks-splitter-bar-size` gives the bars room. A splitter nested in a panel starts from the defaults rather than inheriting these, so set them on the nested splitter itself. A panel renders as a fragment, so a class on it never gets the parent's scope: style it through these variables or its `style` attribute |

### Feedback

| Component | Purpose |
|-----------|---------|
| `KsAlert` | Alert banner for messages and status feedback. Pass `banner` for a full-width system bar (licence, impersonation): square, bottom rule only, body text in `--ks-text-primary` so it reads at AA on the tint. An `#action` slot puts a button on the right of the title (the approval banner's Review); `fill` stretches the content across the row with no gap under the title and clips a description that would widen it; an `#icon` slot replaces the icon drawn from `type` |
| `KsDialog` | Modal dialog (handles focus trap + Escape); `dirty` asks before an accidental close; content that cannot fit the default width widens it to 1024px with a `data-dialog-wide` attribute on an element inside it, so a step that renders it is wide and the others are not; its form labels read `--ks-form-item-label-font-size` / `--ks-form-item-label-font-weight` (md semibold by default) |
| `KsDrawer` | Side drawer / panel; `dirty` asks before an accidental close; `resizable` adds a drag handle, `size` sets the initial width (default 65%) and leaving full screen restores the width held before |
| `KsTooltip` | Hover tooltip |
| `KsPopover` | Popover for contextual content |
| `KsLoading` (`vKsLoading`) | Loading spinner directive |
| `KsMessage` | Toast notification service |
| `KsNotification` | Notification service |
| `KsMessageBox` | Confirmation dialog service |

### Form

| Component | Purpose |
|-----------|---------|
| `KsInput` / `KsPassword` | Text and password inputs; `borderless` drops the border, background and side padding so a search sits flush in a list row (KsFilter "Add filters"); `highlight` pulses the focus ring once, to point at the field a page has just opened on (the prefilled id of a child namespace); `--ks-input-border-color` replaces the border colour in every state (`transparent` when a container draws the border), `--ks-input-icon-color` the prefix and suffix icons; `--ks-input-font-size`, `--ks-input-text-color` and `--ks-input-bg-color` set the text size, colour and background; `--ks-input-wrapper-height`, `--ks-input-border`, `--ks-input-radius` and `--ks-input-inner-padding-end` draw a real border, round the corners and keep text clear of an overlay on the right (`KsAutocomplete` follows the background, `KsDatePicker` the font size); `thinScrollbar` gives a textarea a thin rounded scrollbar where the pointer is coarse |
| `KsSearch` | Search field with a leading magnifier; `borderless` drops the border, shadow and background so it sits flush in a container that draws them (the global search) |
| `KsInputNumber` | Numeric input with increment / decrement |
| `KsSelect` / `KsOption` / `KsOptionGroup` | Dropdown select; `--ks-select-height`, `--ks-select-padding` (default size only) and `--ks-select-font-size` size the field; `--ks-select-bg`, `--ks-select-hover-bg`, `--ks-select-border` and `--ks-select-gap` style the field, and `--ks-select-padding` applies at every size, each keeping its own default |
| `KsAutocomplete` | Autocomplete input with suggestions |
| `KsCheckbox` / `KsCheckboxGroup` / `KsCheckboxButton` | Checkbox variants; `ariaLabel` names a `KsCheckboxButton` whose content is a glyph (`Aa`, `.*`) |
| `KsRadio` / `KsRadioGroup` / `KsRadioButton` | Radio button variants; `--ks-radio-size`, `--ks-radio-dot-size` and `--ks-radio-label-font-size` size the control and its label; `KsRadioButton` reads `--ks-radio-button-padding`, `--ks-radio-button-radius` (every corner, whatever the position), `--ks-radio-button-bg`, `--ks-radio-button-active-bg`, `--ks-radio-button-active-color` and `--ks-radio-button-active-border-color` |
| `KsRadioCardGroup` | Single-select radio group rendered as option cards (title + optional hint/icon/disabled); options-driven via `:options` + `v-model` |
| `KsSwitch` | Toggle switch |
| `KsThemePicker` | Theme chooser, one miniature of the app per theme painted in that theme's own colours; options-driven via `:options` + `v-model`. A `#preview="{option}"` slot replaces the built-in miniature, `columns` lays the options out as a grid, `ariaLabel` names the radiogroup |
| `KsDatePicker` / `KsTimePicker` | Date and time pickers; follow `KsInput`'s `--ks-input-border-color`; `timezone` makes a single `KsDatePicker` show and edit its instant as a wall clock in that zone (pass `dateUtils.currentTimezone()` for the Time Zone preference) and hides "Now" |
| `KsColorPicker` | Color picker; `alphaOnSurface` shows translucent colours over the page surface instead of a checkerboard |
| `KsDurationPicker` | ISO 8601 duration picker |
| `KsCascaderPanel` | Cascading hierarchical selector |
| `KsUpload` | File upload; `--ks-upload-dragger-padding` and `--ks-upload-dragger-bg` style the drop area, and a background set this way holds while a file is dragged over |
| `KsEditor` | Code editor (Monaco); `runGlyphs` (`{id, line, label, disabled?}[]`) puts a run button in the glyph margin on each line and emits `run-glyph` with `{id, shiftKey}`, while `undefined` hides the margin; each glyph is a round tinted badge inset from the editor's edge, turning solid green with a play icon on hover; a glyph with a `mark` (`ran` / `reused` / `failed` / `running` / `skipped`) has its `markLabel` written after the code of its line, in the tone of the mark, and in the button's tooltip, and a `reused`, `failed`, `skipped` or `running` one shows that state's icon and tint instead of the play icon; `runLines` (`{start, end, status}[]`) tints the lines a run is on with the colour of its status (`running` / `breakpoint` / `paused`); `original` mounts a diff, which `options.fullHeight: false` grows to its content and `options.editor.hideUnchangedRegions` folds to the changed lines; `--ks-editor-height` / `--ks-editor-max-height` size the editor area, `--ks-editor-overflow-x` clips it horizontally, `--ks-editor-placeholder-top` moves the placeholder |
| `KsForm` / `KsFormItem` | Form container with validation; `inline` on a `KsFormItem` puts the label and the control on one row, `stacked` puts each child of the content on its own full-width line (the no-code fields); `wideLabel` stretches the label across the row for a `#label` slot that lays out its own content; `--ks-form-item-label-font-size`, `--ks-form-item-label-font-weight` and `--ks-form-item-label-color` style the labels below where they are set; `--ks-form-item-content-width` fixes the control column of an `inline` item |

### Data Display

| Component | Purpose |
|-----------|---------|
| `KsCard` | Card; `bodyStyle` pads and sizes the body, `--ks-card-header-padding` the header; `collapsible` folds it (`v-model:collapsed`), `#headerActions` takes buttons |
| `KsTable` / `KsTableColumn` | Basic table; a row whose `rowClassName` is `selected` gets the selected background; `--ks-table-empty-text-width` widens the empty state (default 50%); `flushExpand` renders expanded rows edge to edge (no cell padding, no border); `--ks-table-action-header-padding-right` sets the right padding of the `row-action` column header (8px by default) |
| `KsDataTable` / `KsFilter` / `KsBulkSelect` | Advanced data table with filtering, sorting, pagination, bulk actions. A filter key with `valueType: "number"` takes a number input; adding `Comparators.BETWEEN` to its comparators offers a min/max pair, sent as `GREATER_THAN_OR_EQUAL_TO` + `LESS_THAN_OR_EQUAL_TO` since the API has no between. A value option's `count` shows as a compact neutral badge next to it in the value lists. A root-level `filters[field][OP]` URL key whose field has no filter key in the configuration belongs to the page: the bar leaves it in place when it rewrites the query (the apps catalog's tag pills). `startDate` and `endDate` are the exception: the time range filter writes them, so the bar always clears them. A filter key with `valueType: "radio"` takes `allLabel` / `allDescription` to name and describe its default option; selecting it omits the filter from the query. A filter key with `hidden: true` is left out of every picker that adds a filter, yet still decodes from the URL and renders as a chip, so old links and saved filters keep working (the executions `scope`). A key with `staticOptions: true` declares its `valueProvider` a fixed local list, so chips and rule rows show the option label instead of the raw value (the executions `origin`). `allowCustomValue` accepts unlisted typed values. **Pagination is fully controlled** — bind `:currentPage` / `:pageSize` (or `v-model:`). See "Data tables & pagination state". Pass `mobileColumns` (`{leading?, title, titleAside?, meta?, metaAside?, actions?}`, each naming a column `prop`, or the `columnKey` of a prop-less actions column) to render a card per row below 768px: `leading` is a status dot, `title` is bold, `titleAside` sits on its right, `meta` columns share the second line joined by a dot and `metaAside` closes it; `actions` is a corner cell on the first line; unlisted columns are hidden, bulk selection is desktop-only, and the regular table returns from 768px. `expandableRow` (`(row) => boolean`) removes the expand arrow from the rows it rejects, next to `forceExpandedRowKeys` for rows that are always open. `--ks-data-table-pagination-margin-bottom` trims the space under the pagination, and `--ks-data-table-pagination-wrap: wrap` lets it wrap onto a second line in a narrow container. `--ks-data-table-content-border` / `--ks-data-table-content-padding-block` rule and pad the area above and below the rows (dashboard tables). |
| `KsEntityLink` | Clickable cross-entity reference (namespace / flow) for table cells — neutral tag with leading icon, violet on hover. Pass `noIcon` in dense embedded tables (e.g. dashboard chart tables, ~90px columns) where the icon's 20px costs more than it tells |
| `KsBadge` | Small indicator badge; `size="small"` shrinks the pill so it sits on an icon button instead of covering it; `type="neutral"` is a grey pill for counts next to content (the KsFilter value counts) |
| `KsNewBadge` | Compact uppercase "NEW" pill flagging a newly shipped feature — caller supplies the label via the default slot |
| `KsTag` / `KsCheckTag` | Tag / label; clickable checkbox-style tag. Both take `truncate` to clip a long label with an ellipsis instead of letting the tag outgrow its container; `--ks-tag-close-color` colours the close glyph at rest; `--ks-tag-font-size` / `--ks-tag-font-weight` set the label and its icon (semibold at the inherited size by default), set on a container of tags |
| `KsAvatar` | Avatar with fallback |
| `KsProgress` | Progress bar; `--ks-progress-track-color` paints the unfilled track; the default slot replaces the percentage text |
| `KsPagination` | Pagination controls |
| `KsNoData` | Default empty state: an icon, a title and a description (`icon`, `title`, `description`, or the default slot for the description) |
| `KsEmptyState` | Page-level empty state: an illustration (`image`), a title, a description, an `#action` slot and a `learnMore` link |
| `KsEmpty` | Deprecated since 2.0 and rejected by eslint in `ui/` and `ui-ee/`: use `KsNoData` or `KsEmptyState` |
| `KsSkeleton` | Skeleton loader |
| `KsId` | Copyable ID display; `--ks-id-color` replaces the link colour |
| `KsDateAgo` | Relative time display ("2 hours ago") |
| `KsSegmented` | Segmented control; object options may carry an `icon` component, rendered before the label. `variant="neutral"` swaps the primary-coloured selection for a grey one with wider segments; `equalWidth` gives every item the width of the widest one while the control still shrink-wraps |
| `KsCollapse` / `KsCollapseItem` | Collapsible sections; `flush` makes a compact navigation tree (no padding, arrow beside the title: the docs table of contents); `--ks-collapse-item-disabled-cursor` replaces the not-allowed cursor of a disabled item; `--ks-collapse-header-padding`, `--ks-collapse-header-border` (kept while the item is open), `--ks-collapse-header-radius`, `--ks-collapse-header-bg` and `--ks-collapse-content-padding` restyle the rows |
| `KsFileTag` | Storage URI rendered as a file reference: a `KsTag` whose symbol comes from the extension, with a readable name (`name`, defaulting to the URI's last segment); the full URI stays in the tooltip |
| `KsTree` | Hierarchical tree view; `--ks-tree-node-height`, `--ks-tree-node-radius`, `--ks-tree-node-hover-bg`, `--ks-tree-node-focus-bg` and `--ks-tree-node-overflow` style the rows; `variant="files"` is the namespace file explorer: a guide line per level, outlined on hover, filled when current or when the node's class is `is-selected` |
| `KsJsonTree` | Read-only JSON tree viewer; leaves holding a storage URI render through `KsFileTag`; an `#actions="{path, value}"` slot puts controls at the end of each row, shown on hover or focus (always on touch) |
| `KsTimeline` / `KsTimelineItem` | Timeline visualization |
| `KsChangeReview` | A change to review before it is applied (a Terraform plan, an Ansible check run): a bar of each kind of change, a filter chip per named segment (`v-model:filter`) and a tab per slot (`v-model:tab`) |
| `KsExecutionStatus` | Execution / task status badge with icon and color; `dot` collapses it to a coloured dot (label kept for screen readers) for dense layouts such as mobile cards; `iconOnly` keeps the icon and moves the label to `aria-label` |
| `KsCodeStatus` | Compact validity badge with icon (`valid` / `error`) — caller supplies the label |
| `KsMarkdown` | Markdown renderer (lazy-load on heavy surfaces); `compact` scales headings down to the UI type scale for markdown inside a panel; `lead` bolds an opening paragraph; `dense` gives small secondary paragraphs for a description in a list; `reference` turns headings into section labels and stacks table rows; `--ks-markdown-paragraph-color` / `-size` / `-line-height` / `-spacing`, `--ks-markdown-list-color`, `--ks-markdown-code-block-spacing`, `--ks-markdown-h3-margin-top`, `--ks-markdown-copy-hover-background` and `--ks-markdown-code-token-size` tune it from a wrapper |

### Charts

| Component | Purpose |
|-----------|---------|
| `KsEchart` | ECharts base wrapper (lazy-load); `seriesLabel` sets the text of a series or pie slice in the external tooltip |
| `KsLine` / `KsBar` / `KsPie` | Line, bar, and pie charts (lazy-load) |
| `KsGraph` | Graph / network visualization (lazy-load) |

### Navigation

| Component | Purpose |
|-----------|---------|
| `KsTabs` / `KsTabPane` | Tabbed interface; in `box` tabs a disabled tab cannot be clicked through; `hideDisabledArrows` hides a scroll arrow once it is disabled; `--ks-tabs-header-margin` spaces the header of `box` and `segmented` tabs |
| `KsMenu` / `KsMenuItem` | Hierarchical menu |
| `KsDropdown` / `KsDropdownMenu` / `KsDropdownItem` | Dropdown menu; pass `danger` on an item to give a destructive or exit action (delete, log out) the error-coloured hover; `--ks-dropdown-danger-bg` / `--ks-dropdown-danger-color` replace that hover's colours |
| `KsTopNavBar` | Top navigation bar; `titleSiblings` reaches the breadcrumb's current page |
| `KsSideBar` / `KsSideBarSection` / `KsSideBarItem` | Left sidebar shell (header / scrollable body / footer slots), section with title, and styled link primitive with icon, active and locked states |
| `KsSelectableListItem` | Button list item with title, optional subtitle and leading slot, selected and disabled states |
| `KsBreadcrumb` / `KsBreadcrumbItem` | Breadcrumb navigation. An item's `siblings` loader (or `children` on the first item, and the `titleSiblings` prop for the current page) adds a chevron whose hover menu lists that level, headed by the level above (its `scope` when the label is not the right name for its content); an entry with a `children` loader flies out its own content to the right, as deep as the tree goes. Level loaders run as soon as the bar renders and an empty result shows no chevron; a loader marked `lazy` (`Object.assign(loader, {lazy: true})`) runs each time its menu opens instead, for a list that costs a request, and always shows the chevron. Fly-outs load once the pointer rests on their row. An entry with `divided` starts a group inside a menu, ruled off from the entries above. Namespace and flow pages build theirs with `useNamespaceBreadcrumb` |
| `KsSteps` / `KsStep` | Step / wizard progress indicator; in `variant="bar"`, a step with `status="error"` draws the segment a process stopped on in `--ks-status-error` |

## Utilities (import from the design system)

- `State`, `STATES`, `LOG_LEVELS` — execution state constants and icons. A state's colour is not a property of the state: read it with `State.getStateColor(name)`, which resolves `--ks-status-*`
- `cssVar(name, opacity?)` — read a `--ks-*` CSS custom property at runtime (use this in JS / chart configs instead of hardcoding hex)
- `dayjs` — the one configured dayjs instance (utc, timezone, duration, advancedFormat, calendar, isoWeek, localizedFormat, minMax, relativeTime, weekOfYear, isSameOrBefore). Never `import dayjs from "dayjs"` in feature code: plugins are registered on this instance, so a bare import silently lacks them
- `dateUtils` — `dateFilter()`, `parseIso()`, `toIsoKeepOffset()`, `currentTimezone()`, `instantToPickerDate()` / `pickerDateToInstant()`, `timezonesWithOffset()`, `currentLocale()`, `setLocale()`, `DATE_FORMAT_STORAGE_KEY`, `TIMEZONE_STORAGE_KEY`
- `durationUtils` — `duration()`, `isValidDuration()`, `humanDuration()` — ISO 8601 ↔ ms and human-readable
- `stringUtils` — `afterLastDot()`
- `escapeHtml()`, `cloneDeep()`, `deepMerge()`, `isDeepEqual()`, `isPlainObject()`, `getPath()`, `setPath()`, `groupBy()`, `mapValues()`, `debounce()`, `throttle()` — the general-purpose helpers that replaced lodash. `debounce`/`throttle` return a function carrying `cancel()` and `flush()`. Do not add `lodash` back for any of these
- `fileUtils` — `isFileUri()`, `fileName()`, `fileExtension()`, `fileIcon()` — storage-URI detection and the file symbol used by `KsFileTag`
- `flowYamlUtils` — YAML parsing / manipulation for flow definitions
- `Comparators` — enum of filter comparison operators
- Filter helpers — `decodeSearchParams()`, `encodeFiltersToQuery()`, `getUniqueFilters()`, etc.
- `applyDefaultFilters()`, `useRouteFilterPolicy()` — filter composables
- `sortFromQuery(route.query.sort, fallback)`: the `defaultSort` of a URL-driven `KsDataTable`, so its sort arrow matches the rows after a refresh
- `designSystemLocale`, `setDesignSystemLocale`, `registerDesignSystemI18n` — i18n
- `designSystemI18nReady()` — the locale registration the plugin's `install` started, to await instead of leaving it in flight (the unit setup awaits it after each test)
- `designSystemAsyncComponentsReady()` — the lazy imports of `KsMarkdown`, the charts and `KsEditor` still in flight, and the render of what they loaded, awaited by the unit setup after each test so a spec that mounts one is not torn down mid-import

## Composables

- `useTheme()` — detects and tracks dark / light mode via MutationObserver. Use this instead of reading `document.documentElement` yourself.
- `useFilters`, `useSavedFilters`, `useDefaultFilter`, `usePreAppliedFilters`, `useRouteFilterPolicy`, `useTableColumns`, `useDataOptions`, `useDragAndDrop`, `usePeriodicRefresh` — data-table filter composables
- `useDiscardGuard(isDirty, {message?})` — confirm-before-discard behind the `dirty` prop of `KsDialog` / `KsDrawer`; see "Unsaved input in modals (discard guard)"
- `useTaskIcon()` — resolves the app-provided task-icon component via `TASK_ICON_INJECTION_KEY` (falling back to a generic placeholder icon). The app provides its own `TaskIcon` component once, at bootstrap (`app.provide(TASK_ICON_INJECTION_KEY, TaskIcon)`) — the design system cannot own that component since it depends on the app's plugin-icon backend API. Used internally by `KsEditor` (Monaco suggestion icons) and the `@kestra-io/topology` package (graph node icons) so both share the same app-provided instance.

## Design tokens

Tokens are CSS custom properties declared in [`ks-theme-light.css`](packages/design-system/src/assets/styles/ks-theme-light.css), [`ks-theme-dark.css`](packages/design-system/src/assets/styles/ks-theme-dark.css) and  [`ks-theme-dark-2.css`](packages/design-system/src/assets/styles/ks-theme-dark-2.css). Each token is **semantic** — it describes *what the value means*, not what color it is. That is what makes dark mode and rebrands trivial.

**Always use `var(--ks-*)` in component `<style>` blocks** — not SCSS variables, not hex codes, not `--el-*`, not `--bs-*`.

Token families currently exposed:

- `--ks-bg-*` — backgrounds: surfaces (`base`, `surface`, `elevated`, `sidebar`, `input`, `overlay`, `scrim`), interaction states (`hover`, `hover-elevated`, `active`, `inactive`), component fills (`badge`, `tag`, `tag-hover`, `tag-active`, `tag-inactive`), plus per-state (`--ks-bg-success`, `--ks-bg-error`, `--ks-bg-warning`, `--ks-bg-info`)
- `--ks-border-*` — `default` / `subtle` / `strong` borders, `focus`, plus per-state (`error`, `success`, `warning`, `info`)
- `--ks-text-*` — text colors: `primary`, `secondary`, `dim`, `muted`, `inactive`, `link`, named (`blue`, `green`), plus per-state (`error`, `success`, `warning`, `info`)
- `--ks-icon-*` — icon colors: `default`, `hover`, `active`, `inactive`, `muted`, plus per-state
- `--ks-btn-*` — button background / border / text variants (`primary`, `secondary`, `run`, `success`) across `default` / `hover` / `active` / `inactive` states
- `--ks-toggle-*` — toggle / switch states (`default`, `hover`, `active`, `inactive`, `playground`)
- `--ks-dropdown-*`, `--ks-scrollbar-*`, `--ks-shadow-*` — component-specific tokens
- `--ks-chart-categorical-1` … `-10`: palette for chart categories with no status meaning; dashboard charts hand them out with `chartCategoryColors()`
- `--ks-status-*` — palette for charts and status (`success`, `error`, `warning`, `info`, `running`, `pending`, `neutral`); pair with `cssVar("--ks-status-success")` in JS
- `--ks-editor-*`, `--ks-dependencies-*`, `--ks-topology-*` — domain-specific surfaces
- `--ks-opacity-disabled` — opacity of a disabled control (`KsSideBarItem`, the product tour's Blueprints nudge), declared in [`ks-tokens.css`](packages/design-system/src/assets/styles/ks-tokens.css); use it instead of writing `0.5` again

When a needed token is missing, **add it** to all three of `ks-theme-light.css`, `ks-theme-dark.css` and `ks-theme-dark-2.css` (and review with design) rather than picking a raw color.

**SCSS variables — only inside `ui/packages/design-system/`, never in feature code:**

- **Brand:** `$base-primary-500` (primary, `#8405FF`)
- **Status palette:** `$base-green-500` (success), `$base-red-500` (danger), `$base-orange-500` (warning), `$base-blue-500` (info)
- **Grays:** `$base-gray-50` … `$base-gray-950`

These exist for Sass that still has to compile Element Plus; the generated [`ks-palette.css`](packages/design-system/src/assets/styles/ks-palette.css) declares the same palette as `--ks-<family>-<step>`. They are not API for feature code — feature code should reach the same values through `--ks-*` tokens.

A package that genuinely needs the palette (`@kestra-io/topology`, an external app) imports it with `@use "@kestra-io/design-system/styles/color-palette"`, never through a `src/assets/styles/...` path: only the dedicated export resolves the same way on every OS and in the published package.
