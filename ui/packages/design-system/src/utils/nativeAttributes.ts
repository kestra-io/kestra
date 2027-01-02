import type {Options as MotionOptions} from "motion-v"

// motion-v merges its options into Vue's HTMLAttributes; a native attribute wrapper never takes them.
export type NativeAttributes<T> = {[K in keyof T as K extends `on${string}` | keyof MotionOptions ? never : K]: T[K]}
