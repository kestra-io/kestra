const FEATURE_STYLES = ["src/**/*.{vue,scss,css}", "packages/topology/src/**/*.{vue,scss,css}"]

const TOKENIZED_LENGTHS = {
    "/^padding/": ["px"],
    "/^margin/": ["px"],
    "/^(row-|column-)?gap$/": ["px"],
    "/^inset/": ["px"],
    "/^border(-[a-z]+)*-radius$/": ["px"],
    "font-size": ["px"],
}

/** @type {import('stylelint').Config} */
export default {
    plugins: ["./scripts/tokens/stylelintPlugin.mjs"],
    rules: {"ks/no-undeclared-custom-property": true},
    reportDescriptionlessDisables: true,
    reportNeedlessDisables: true,
    overrides: [
        {files: ["**/*.vue"], customSyntax: "postcss-html"},
        {files: ["**/*.scss"], customSyntax: "postcss-scss"},
        {
            files: FEATURE_STYLES,
            rules: {
                "declaration-property-unit-disallowed-list": [TOKENIZED_LENGTHS, {
                    message: (property, unit) => `"${unit}" in "${property}": use a --ks-spacing-*, --ks-radius-* or --ks-font-size-* token, or the exact rem value when no token fits (ui/AGENTS.md golden rules 3 and 6)`,
                }],
            },
        },
        {files: ["packages/topology/src/standalone.css"], rules: {"declaration-property-unit-disallowed-list": null}},
    ],
    ignoreFiles: ["**/node_modules/**", "**/dist/**", "**/coverage/**", "**/storybook-static/**"],
}
