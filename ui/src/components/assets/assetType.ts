// Only a Java class name is cut to its simple name: a dotted API group such as networking.k8s.io/v1/Ingress is a type of its own.
const JAVA_CLASS_NAME = /^(?:[a-z_][a-z0-9_]*\.)+([A-Z]\w*)$/

export function assetTypeLabel(type?: string): string {
    return type?.match(JAVA_CLASS_NAME)?.[1] ?? type ?? ""
}
