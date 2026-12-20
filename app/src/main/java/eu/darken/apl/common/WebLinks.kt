package eu.darken.apl.common

import java.net.URI

/** Only these open in a browser; "javascript:alert(1)", "https:foo" or "/path" do not. */
fun String.isWebLink(): Boolean {
    val uri = runCatching { URI(this) }.getOrNull() ?: return false
    if (!uri.isAbsolute || uri.host == null) return false
    return uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true)
}
