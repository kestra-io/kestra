const pebbleStart = "(?:\\{\\{|\\{%)[\\n ]*"
const fieldWithoutDotCapture = "([^()}:%~+.\\n '\"]*)(?![^()}%\\n ])"
const dotAccessedFieldWithParentCapture = "([^()}:%~+\\n '\"]*)\\." + fieldWithoutDotCapture
const statementKeywords = "(?:\\b(?:if|for\\s+\\w+\\s+in|set\\s+\\w+\\s*=|elseif|else|not|and|or)\\b)"
// These only separate terms in some positions: `my-task`, `a:b` and `each[0].value` are single terms.
const contextualSeparators = "(?:[:-](?=[\\n ])|\\[(?![^\\]]*\\])|(?<=[\\n ])(?:isIn|equals|contains)(?=[\\n ]))"
// A separator must never also match as a token, or a failed match backtracks exponentially.
const skippedTermToken = "(?:\"[^\"]*\")|(?:'[^']*')|(?:(?!" + statementKeywords + "|" + contextualSeparators + ")[^\"'~+}%=!<>(,?*/])|(?:\\}(?!\\}))|(?:%(?![}\\n ]))"
const termSeparator = "[~+=!<>(,?*/]|%(?=[\\n ])|" + statementKeywords + "|" + contextualSeparators + "|(?:(?:\\}\\}|%\\})[\\n ]*(?:\\{\\{|\\{%))"
const maybeTextFollowedBySeparator = "(?:(?:" + skippedTermToken + ")*(?:" + termSeparator + "))*[\\n ]*"
const paramKey = "[^\\n ()~+},:=%]+"
const paramValue = "(?:(?:\"[^\"]*\")|(?:'[^']*')|[^,)}\"'])*(?:\"[^\"]*|'[^']*)?"
const maybeParams = "(" +
    "(?:[\\n ]*" + paramKey + "[\\n ]*=[\\n ]*" + paramValue + "(?:[\\n ]*,[\\n ]*)?)+)?" +
    "([^\\n ()~+},:=%]*)?"
const functionWithMaybeParams = "([^\\n()},:~% ]+)\\(" + maybeParams

export default {
    beforeSeparator: (additionalSeparators: string[] = []) => `([^\\}:%\\n ${additionalSeparators.join("")}]*)`,
    /** [fullMatch, dotForbiddenField] */
    capturePebbleVarRoot: `${pebbleStart}${maybeTextFollowedBySeparator}${fieldWithoutDotCapture}`,
    /** [fullMatch, parentFieldMaybeIncludingDots, childField] */
    capturePebbleVarParent: `${pebbleStart}${maybeTextFollowedBySeparator}${dotAccessedFieldWithParentCapture}`,
    /** [fullMatch, functionName, textBetweenParenthesis, maybeTypedWordStart] */
    capturePebbleFunction: `${pebbleStart}${maybeTextFollowedBySeparator}${functionWithMaybeParams}`,
    captureStringValue: "^[\"']([^\"']+)[\"']$",
}
