package app.sbridge.android

import org.w3c.dom.Element
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

internal data class UssdMenu(
    val message: String,
    val send: Point,
    val field: Point?,
    val input: String?,
    val cancel: Point?
) {
    data class Point(val x: Int, val y: Int)

    companion object {
        private val code = Regex("[*#][0-9*#]{1,30}#")
        private val reply = Regex("[0-9*#]{1,32}")
        private val bounds = Regex("\\[(\\d{1,5}),(\\d{1,5})]\\[(\\d{1,5}),(\\d{1,5})]")
        private val localCodes = setOf("*#06#", "*#07#")
        // *31# and #31# show or hide caller ID for this one call only.
        private val oneCallCallerId = Regex("[*#]31#[+]?[0-9]{1,32}")

        fun resemblesCode(value: String) = value.endsWith('#') && (value.startsWith('*') || value.startsWith('#'))

        // Pause (,) and wait (;) only add DTMF after the call connects, so judge the part the network dials.
        // Supplementary service codes followed by a number (for example **21*target#123) still change settings.
        fun dialsCode(number: String): Boolean {
            val network = networkPortion(number)
            if (oneCallCallerId.matches(network)) return false
            return resemblesCode(network) || (network.startsWith('*') || network.startsWith('#')) && '#' in network
        }

        // Matches PhoneNumberUtils.extractNetworkPortion for numbers already reduced to +0-9*#,;.
        fun networkPortion(number: String) = number.takeWhile { it != ',' && it != ';' }

        fun validCode(value: String) = code.matches(value) && value !in localCodes &&
            !value.startsWith("**04") && !value.startsWith("**05") && !value.startsWith("*#*#") &&
            !(value.startsWith("##") && value.endsWith("##"))

        fun validReply(value: String) = reply.matches(value)

        // shortcut: exact telephony dialog IDs only, add a verified layout for each additional ROM.
        fun read(xml: String, trusted: Set<String>): UssdMenu? {
            require(xml.length <= 256_000 && !xml.contains("<!"))
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(InputSource(StringReader(xml)))
            require(doc.documentElement.tagName == "hierarchy")
            val nodes = doc.getElementsByTagName("node")
            fun Element.attr(key: String) = getAttribute(key)
            for (i in 0 until nodes.length) {
                val node = nodes.item(i) as Element
                val pkg = node.attr("package")
                if (pkg !in trusted || node.attr("resource-id") !in setOf("android:id/message", "$pkg:id/message")) continue
                val message = node.attr("text").trim().take(2_000).takeIf(String::isNotBlank) ?: continue
                var group = node.parentNode as? Element
                while (group?.tagName == "node" && group.attr("package") == pkg) {
                    val children = group.getElementsByTagName("node")
                    val owned = (0 until children.length).map { children.item(it) as Element }
                        .filter { it.attr("package") == pkg }
                    fun button(id: String) = owned.singleOrNull {
                        it.attr("resource-id") in setOf("android:id/$id", "$pkg:id/$id") &&
                            it.attr("enabled") == "true" && it.attr("clickable") == "true"
                    }?.let { point(it.attr("bounds")) }
                    val send = button("button1")
                    if (send != null) {
                        val fields = owned.filter { it.attr("class") == "android.widget.EditText" }
                        if (fields.size > 1) return null
                        val edit = fields.singleOrNull()
                        val field = edit?.let {
                            if (it.attr("resource-id") != "$pkg:id/input_field" ||
                                it.attr("enabled") != "true" || it.attr("password") == "true") return null
                            point(it.attr("bounds")) ?: return null
                        }
                        val cancel = button("button2")
                        if (field != null && cancel == null) return null
                        if (field == null && cancel != null) return null
                        return UssdMenu(message, send, field, edit?.attr("text"), cancel)
                    }
                    group = group.parentNode as? Element
                }
            }
            return null
        }

        private fun point(value: String): Point? {
            val match = bounds.matchEntire(value) ?: return null
            val (left, top, right, bottom) = match.groupValues.drop(1).map(String::toInt)
            return if (left < right && top < bottom) Point((left + right) / 2, (top + bottom) / 2) else null
        }
    }
}
