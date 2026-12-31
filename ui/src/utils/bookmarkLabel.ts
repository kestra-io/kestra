export type BookmarkLabelParams = Record<string, string | number>

export type BookmarkLabelPart = string | {key: string; params?: BookmarkLabelParams}

export type BookmarkLabel = string | BookmarkLabelPart[]

type Translate = (key: string, params?: BookmarkLabelParams) => string

export function resolveBookmarkLabel(parts: BookmarkLabelPart[], t: Translate): string {
    return parts
        .map(part => typeof part === "string" ? part : t(part.key, part.params))
        .join(": ")
}
