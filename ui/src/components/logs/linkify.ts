// inspired from https://kerkour.com/vuejs-3-router-links-dynamic-vhtml
import type {Router} from "vue-router"

/**
 * Applies `replace` to the text between the tags of sanitized HTML and leaves the tags as they are,
 * since markup inserted in an attribute value would undo the sanitization.
 */
export function replaceInText(html: string, replace: (text: string) => string): string {
    return html.replace(/<[^>]*>|[^<]+/g, (token) => token.startsWith("<") ? token : replace(token))
}

/**
 * Converts [[link execution="..." flowId="..." namespace="..."]] patterns in the text
 * of sanitized HTML into <router-md> tags for later DOM linkification.
 */
export function processLinkTags(html: string): string {
    return replaceInText(html, (text) => text.replace(/\[\[link\s+([^[\]]+)\]\]/g, (match, attrs) => {
        const attrMap: Record<string, string> = {}
        const attrRegex = /(\w+)="([^"]*)"/g
        let attrMatch
        while ((attrMatch = attrRegex.exec(attrs)) !== null) {
            attrMap[attrMatch[1]] = attrMatch[2]
        }
        const {execution, flowId, namespace} = attrMap
        if (!execution || !flowId || !namespace) {
            return match
        }
        return `<router-md execution="${execution}" flowId="${flowId}" namespace="${namespace}"></router-md>`
    }))
}

function gotoRoute(event: MouseEvent, route: any, router: Router) {
  const {altKey, ctrlKey, metaKey, shiftKey, button} = event
  // ignore with control keys
  if (metaKey || altKey || ctrlKey || shiftKey) {
    return
  }

  // ignore right clicks
  if (button !== undefined && button !== 0) {
    return
  }
  event.preventDefault()
  router.push(route)
}

/**
 * Transform router-md elements in an html element use 
 * the vue-router methods instead of natural links 
 * @param element 
 */
export default function linkify(element?: HTMLElement, router?: Router) {
  if (!element || !router) {
    return
  }
  const links = element?.getElementsByTagName("router-md") ?? []

  Array.from(links).forEach((link: Element) => {
    if (!(link instanceof HTMLElement)) {
      return
    }

    const execution = link.getAttribute("execution")
    const namespace = link.getAttribute("namespace")
    const flowId = link.getAttribute("flowId")

    const executionRoute = {name: "executions/update", params: {id: execution, namespace: namespace, flowId: flowId}}
    const executionUrl = router.resolve(executionRoute)
    const flowRoute = {name: "flows/update", params: {namespace: namespace, id: flowId}}
    const flowUrl = router.resolve(flowRoute)

    // we create the anchor nodes
    const anchorNodeExection = document.createElement("a")
    anchorNodeExection.href = executionUrl.href
    anchorNodeExection.textContent = execution
    anchorNodeExection.onclick = (event: MouseEvent) => {
        gotoRoute(event, executionRoute, router)
    }

    const anchorNodeFlow = document.createElement("a")
    anchorNodeFlow.href = flowUrl.href
    anchorNodeFlow.textContent = `${namespace}.${flowId}`
    anchorNodeFlow.onclick = (event: MouseEvent) => {
      gotoRoute(event, flowRoute, router)
    }

    // finally we rebuild the router-md component with the new links
    link.replaceWith(anchorNodeExection)
    anchorNodeExection.after(anchorNodeFlow)
    anchorNodeExection.after(document.createTextNode(" for flow "))
  })
}
