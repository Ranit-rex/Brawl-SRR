package com.brawlssr.builder

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader

/** A tiny, technology-neutral description of a screen: enough to draw a faithful-looking mock. */
data class UiNode(
    val tag: String,
    val attrs: Map<String, String> = emptyMap(),
    val children: List<UiNode> = emptyList()
)

/** Result of reading a source file: what it uses and what it would show. */
data class CodeUi(
    val technology: List<String>,
    val screens: List<String>,
    val counts: Map<String, Int>,
    val root: UiNode?,
    val html: String? = null
)

object UiParsers {
    private class Builder(val tag: String, val attrs: Map<String, String>) {
        val children = mutableListOf<UiNode>()
    }

    /** Parses an Android layout XML (source text or a compiled resource parser) into a [UiNode] tree. */
    fun parseLayout(parser: XmlPullParser, resolve: (String) -> String = { it }): UiNode? {
        val stack = ArrayDeque<Builder>()
        var root: UiNode? = null
        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val attrs = mutableMapOf<String, String>()
                        for (i in 0 until parser.attributeCount) {
                            attrs[parser.getAttributeName(i).substringAfter(':')] = resolve(parser.getAttributeValue(i))
                        }
                        stack.addLast(Builder(parser.name, attrs))
                    }
                    XmlPullParser.END_TAG -> {
                        val done = stack.removeLast()
                        val node = UiNode(done.tag, done.attrs, done.children)
                        if (stack.isEmpty()) root = node else stack.last().children.add(node)
                    }
                }
                event = parser.next()
            }
        } catch (_: Exception) {
            return root
        }
        return root
    }

    fun parseLayoutText(text: String): UiNode? = try {
        val parser = android.util.Xml.newPullParser()
        parser.setInput(StringReader(text))
        parseLayout(parser)
    } catch (_: Exception) {
        null
    }

    private data class Hit(val pos: Int, val kind: String, val label: String, val secret: Boolean = false)

    private fun node(kind: String, label: String, secret: Boolean = false): UiNode = when (kind) {
        "Text" -> UiNode("TextView", mapOf("text" to label))
        "Button" -> UiNode("Button", mapOf("text" to label))
        "Field" -> UiNode("EditText", mapOf("hint" to label, "inputType" to if (secret) "textPassword" else "text"))
        "Image" -> UiNode("ImageView")
        "List" -> UiNode("RecyclerView")
        "Check" -> UiNode("CheckBox", mapOf("text" to label))
        "Switch" -> UiNode("Switch", mapOf("text" to label))
        "Bar" -> UiNode("Toolbar", mapOf("title" to label))
        else -> UiNode(kind)
    }

    /** Reads source text of common UI technologies and extracts a screen-like list of widgets. */
    fun analyze(fileName: String, text: String): CodeUi? {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext == "xml") {
            val root = parseLayoutText(text) ?: return null
            val known = root.tag.substringAfterLast('.')
            val isLayout = known.endsWith("Layout") || known.endsWith("View") || known in setOf("ScrollView", "LinearLayout", "androidx.constraintlayout.widget.ConstraintLayout") || root.children.isNotEmpty()
            if (!isLayout || root.tag in setOf("manifest", "resources", "vector", "selector", "shape", "layer-list", "set", "animated-vector")) return null
            return CodeUi(listOf("Android XML layout"), emptyList(), countNodes(root), root)
        }
        if (ext == "html" || ext == "htm") {
            return CodeUi(listOf("HTML / CSS"), emptyList(), emptyMap(), null, html = text)
        }
        val tech = mutableListOf<String>()
        val hits = mutableListOf<Hit>()
        val screens = mutableListOf<String>()
        val consumed = mutableListOf<IntRange>()

        fun window(from: Int, length: Int) = text.substring(from, minOf(text.length, from + length))

        when {
            (ext == "kt" || ext == "java") && text.contains("androidx.compose") -> {
                tech += "Kotlin"; tech += "Jetpack Compose"
                Regex("""@Composable\s+(?:internal\s+|private\s+|public\s+)?fun\s+(\w+)""").findAll(text).forEach { screens += it.groupValues[1] }
                Regex("""\b(?:Outlined|Filled|Elevated|Icon|Text)?Button\s*\(""").findAll(text).forEach { m ->
                    val w = window(m.range.last + 1, 400)
                    val label = Regex("""Text\(\s*(?:text\s*=\s*)?"([^"]*)"""").find(w)
                    if (label != null) consumed += (m.range.last + 1 + label.range.first)..(m.range.last + 1 + label.range.last)
                    hits += Hit(m.range.first, "Button", label?.groupValues?.get(1) ?: "Button")
                }
                Regex("""\b(?:Outlined)?TextField\s*\(""").findAll(text).forEach { m ->
                    val w = window(m.range.last + 1, 500)
                    val label = Regex("""(?:label|placeholder)\s*=\s*\{\s*Text\(\s*"([^"]*)"""").find(w)
                    if (label != null) consumed += (m.range.last + 1 + label.range.first)..(m.range.last + 1 + label.range.last)
                    hits += Hit(m.range.first, "Field", label?.groupValues?.get(1) ?: "Text field", w.contains("PasswordVisualTransformation"))
                }
                Regex("""\bText\(\s*(?:text\s*=\s*)?"([^"]*)"""").findAll(text).forEach { m ->
                    if (consumed.none { m.range.first in it }) hits += Hit(m.range.first, "Text", m.groupValues[1])
                }
                Regex("""\b(?:Checkbox|Switch)\s*\(""").findAll(text).forEach { hits += Hit(it.range.first, if (it.value.startsWith("Switch")) "Switch" else "Check", "Option") }
                Regex("""\b(?:Image|AsyncImage|Icon)\s*\(""").findAll(text).forEach { hits += Hit(it.range.first, "Image", "") }
                Regex("""\b(?:LazyColumn|LazyRow|LazyVerticalGrid)\s*\(""").findAll(text).forEach { hits += Hit(it.range.first, "List", "") }
                Regex("""\b(?:CenterAligned|Small|Medium|Large)?TopAppBar\s*\(""").findAll(text).forEach { m ->
                    val title = Regex("""title\s*=\s*\{\s*Text\(\s*"([^"]*)"""").find(window(m.range.last + 1, 300))
                    hits += Hit(m.range.first, "Bar", title?.groupValues?.get(1) ?: "")
                    if (title != null) consumed += (m.range.last + 1 + title.range.first)..(m.range.last + 1 + title.range.last)
                }
            }
            ext == "dart" && text.contains("package:flutter") -> {
                tech += "Dart"; tech += "Flutter"
                Regex("""class\s+(\w+)\s+extends\s+(?:Stateless|Stateful)Widget""").findAll(text).forEach { screens += it.groupValues[1] }
                Regex("""\b(?:Elevated|Text|Outlined|Filled)Button\s*\(""").findAll(text).forEach { m ->
                    val label = Regex("""Text\(\s*['"]([^'"]*)['"]""").find(window(m.range.last + 1, 300))
                    if (label != null) consumed += (m.range.last + 1 + label.range.first)..(m.range.last + 1 + label.range.last)
                    hits += Hit(m.range.first, "Button", label?.groupValues?.get(1) ?: "Button")
                }
                Regex("""\bText(?:Form)?Field\s*\(""").findAll(text).forEach { m ->
                    val w = window(m.range.last + 1, 400)
                    val label = Regex("""(?:labelText|hintText)\s*:\s*['"]([^'"]*)['"]""").find(w)
                    hits += Hit(m.range.first, "Field", label?.groupValues?.get(1) ?: "Text field", w.contains("obscureText: true"))
                }
                Regex("""\bText\(\s*['"]([^'"]*)['"]""").findAll(text).forEach { m ->
                    if (consumed.none { m.range.first in it }) hits += Hit(m.range.first, "Text", m.groupValues[1])
                }
                Regex("""\b(?:Image\.\w+|Icon)\s*\(""").findAll(text).forEach { hits += Hit(it.range.first, "Image", "") }
                Regex("""\b(?:ListView|GridView)(?:\.\w+)?\s*\(""").findAll(text).forEach { hits += Hit(it.range.first, "List", "") }
                Regex("""\bAppBar\s*\(""").findAll(text).forEach { m ->
                    val title = Regex("""title\s*:\s*(?:const\s+)?Text\(\s*['"]([^'"]*)['"]""").find(window(m.range.last + 1, 200))
                    hits += Hit(m.range.first, "Bar", title?.groupValues?.get(1) ?: "")
                    if (title != null) consumed += (m.range.last + 1 + title.range.first)..(m.range.last + 1 + title.range.last)
                }
            }
            (ext == "js" || ext == "jsx" || ext == "tsx" || ext == "ts") && (text.contains("react-native") || text.contains("<View")) -> {
                tech += if (ext == "ts" || ext == "tsx") "TypeScript" else "JavaScript"; tech += "React Native"
                Regex("""(?:function|const)\s+(\w*(?:Screen|Page|View))\b""").findAll(text).forEach { screens += it.groupValues[1] }
                Regex("""<Text[^>]*>([^<{]{1,80})</Text>""").findAll(text).forEach { hits += Hit(it.range.first, "Text", it.groupValues[1].trim()) }
                Regex("""<Button[^>]*title=["']([^"']*)["']""").findAll(text).forEach { hits += Hit(it.range.first, "Button", it.groupValues[1]) }
                Regex("""<(?:TouchableOpacity|Pressable)[^>]*>""").findAll(text).forEach { hits += Hit(it.range.first, "Button", "Button") }
                Regex("""<TextInput[^>]*placeholder=["']([^"']*)["'][^>]*>""").findAll(text).forEach { hits += Hit(it.range.first, "Field", it.groupValues[1], it.value.contains("secureTextEntry")) }
                Regex("""<Image\b""").findAll(text).forEach { hits += Hit(it.range.first, "Image", "") }
                Regex("""<(?:FlatList|ScrollView)\b""").findAll(text).forEach { hits += Hit(it.range.first, "List", "") }
            }
            ext == "swift" && text.contains("SwiftUI") -> {
                tech += "Swift"; tech += "SwiftUI"
                Regex("""struct\s+(\w+)\s*:\s*View""").findAll(text).forEach { screens += it.groupValues[1] }
                Regex("""\bButton\(\s*"([^"]*)"""").findAll(text).forEach { hits += Hit(it.range.first, "Button", it.groupValues[1]) }
                Regex("""\b(Secure)?Field\(\s*"([^"]*)"""").findAll(text).forEach { hits += Hit(it.range.first, "Field", it.groupValues[2], it.groupValues[1].isNotEmpty()) }
                Regex("""\bTextField\(\s*"([^"]*)"""").findAll(text).forEach { hits += Hit(it.range.first, "Field", it.groupValues[1]) }
                Regex("""\bSecureField\(\s*"([^"]*)"""").findAll(text).forEach { hits += Hit(it.range.first, "Field", it.groupValues[1], true) }
                Regex("""\bText\(\s*"([^"]*)"""").findAll(text).forEach { hits += Hit(it.range.first, "Text", it.groupValues[1]) }
                Regex("""\bImage\(""").findAll(text).forEach { hits += Hit(it.range.first, "Image", "") }
                Regex("""\bList\s*[({]""").findAll(text).forEach { hits += Hit(it.range.first, "List", "") }
            }
            else -> return null
        }

        val ordered = hits.sortedBy { it.pos }.distinctBy { it.pos }
        if (ordered.isEmpty() && screens.isEmpty()) return null
        val nodes = ordered.map { node(it.kind, it.label, it.secret) }
        val root = UiNode("LinearLayout", mapOf("orientation" to "vertical"), nodes)
        return CodeUi(tech, screens.distinct(), countNodes(root), root)
    }

    fun countNodes(root: UiNode): Map<String, Int> {
        val counts = linkedMapOf<String, Int>()
        fun visit(n: UiNode) {
            val tag = n.tag.substringAfterLast('.')
            val kind = when {
                tag.contains("Button", true) -> "Buttons"
                tag.endsWith("EditText") || tag.contains("TextInput") || tag.endsWith("TextField") -> "Text fields"
                tag.endsWith("TextView") || tag == "Text" || tag == "MaterialTextView" -> "Texts"
                tag.contains("Image", true) -> "Images"
                tag.contains("RecyclerView") || tag.contains("ListView") || tag.contains("LazyColumn") -> "Lists"
                tag.contains("CheckBox") || tag.contains("Switch") || tag.contains("Radio") -> "Toggles"
                else -> null
            }
            if (kind != null) counts[kind] = (counts[kind] ?: 0) + 1
            n.children.forEach { visit(it) }
        }
        visit(root)
        return counts
    }
}

private val phoneBg = Color(0xFFF6F7F9)
private val ink = Color(0xFF1F2328)
private val subtle = Color(0xFF6E7781)
private val primary = Color(0xFF2F6FED)

/** Draws the [root] on a light "phone screen" so a layout or screen can be judged at a glance. */
private fun previewColor(value: String?, fallback: Color): Color {
    if (value.isNullOrBlank()) return fallback
    return try {
        Color(android.graphics.Color.parseColor(value.trim().substringBefore('/')))
    } catch (_: Exception) {
        when (value.trim().lowercase()) {
            "white" -> Color.White
            "black" -> Color.Black
            "transparent" -> Color.Transparent
            else -> fallback
        }
    }
}

@Composable
fun PhonePreview(root: UiNode) {
    val screenColor = previewColor(root.attrs["background"], phoneBg)
    Column(
        Modifier.fillMaxWidth()
            .background(Color(0xFF101318), RoundedCornerShape(22.dp))
            .border(3.dp, Color(0xFF3D444D), RoundedCornerShape(22.dp))
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("9:41", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            Text("●  ▮▮  ▰", color = Color.White, fontSize = 9.sp)
        }
        Column(
            Modifier.fillMaxWidth().weight(1f, fill = false)
                .background(screenColor, RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RenderNode(root, 0)
        }
        Box(
            Modifier.fillMaxWidth().padding(vertical = 2.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(Modifier.size(width = 72.dp, height = 4.dp).background(Color(0xFFB8BEC8), RoundedCornerShape(4.dp)))
        }
    }
}

private val horizontalValues = setOf("horizontal", "0")

@Composable
private fun RenderNode(n: UiNode, depth: Int) {
    val tag = n.tag.substringAfterLast('.')
    val text = n.attrs["text"].orEmpty()
    when {
        tag.contains("Toolbar") || tag.contains("TopAppBar") || tag.contains("ActionBar") -> {
            Box(Modifier.fillMaxWidth().background(primary, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 12.dp)) {
                Text(n.attrs["title"].orEmpty().ifBlank { "App bar" }, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
        }
        tag.contains("Button", true) || tag == "TouchableOpacity" -> {
            val label = text.ifBlank { n.attrs["title"].orEmpty().ifBlank { "Button" } }
            Box(Modifier.fillMaxWidth().background(previewColor(n.attrs["backgroundTint"] ?: n.attrs["background"], primary), RoundedCornerShape(10.dp)).padding(vertical = 11.dp), contentAlignment = Alignment.Center) {
                Text(label, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }
        }
        tag.endsWith("EditText") || tag.contains("TextInput") || tag.endsWith("TextField") -> {
            val hint = n.attrs["hint"].orEmpty().ifBlank { text.ifBlank { "Text field" } }
            val secret = n.attrs["inputType"].orEmpty().contains("assword")
            Box(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(8.dp)).border(1.dp, Color(0xFFB8C0CC), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 11.dp)) {
                Text(if (secret) "$hint   ••••" else hint, color = subtle, fontSize = 13.sp)
            }
        }
        tag.endsWith("TextView") || tag == "Text" || tag == "MaterialTextView" -> {
            val size = n.attrs["textSize"]?.filter { it.isDigit() || it == '.' }?.toFloatOrNull()?.coerceIn(10f, 28f) ?: 14f
            val bold = n.attrs["textStyle"].orEmpty().contains("bold")
            Text(text.ifBlank { "Text" }, color = previewColor(n.attrs["textColor"], ink), fontSize = size.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
        }
        tag.contains("Image", true) -> {
            Box(Modifier.size(56.dp).background(Color(0xFFD0D7DE), RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) { Text("🖼", fontSize = 20.sp) }
        }
        tag.contains("CheckBox") || tag.contains("Switch") || tag.contains("Radio") -> {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(18.dp).background(Color.White, if (tag.contains("Radio")) CircleShape else RoundedCornerShape(4.dp)).border(2.dp, primary, if (tag.contains("Radio")) CircleShape else RoundedCornerShape(4.dp)))
                Text(text.ifBlank { "Option" }, color = ink, fontSize = 13.sp)
            }
        }
        tag.contains("RecyclerView") || tag.contains("ListView") || tag.contains("LazyColumn") -> {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(3) {
                    Row(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(8.dp)).padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.size(28.dp).background(Color(0xFFD0D7DE), CircleShape))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.fillMaxWidth(0.5f).height(8.dp).background(Color(0xFFB8C0CC), RoundedCornerShape(4.dp)))
                            Box(Modifier.fillMaxWidth(0.3f).height(6.dp).background(Color(0xFFD0D7DE), RoundedCornerShape(3.dp)))
                        }
                    }
                }
            }
        }
        tag.contains("ProgressBar") -> Text("⏳ loading…", color = subtle, fontSize = 12.sp)
        n.children.isNotEmpty() -> {
            val horizontal = n.attrs["orientation"] in horizontalValues
            if (horizontal) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    n.children.take(12).forEach { child -> Box(Modifier.weight(1f, fill = false)) { RenderNode(child, depth + 1) } }
                }
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    n.children.take(60).forEach { RenderNode(it, depth + 1) }
                }
            }
        }
        else -> {
            Box(Modifier.background(Color(0xFFE6EAF0), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp)) {
                Text("<$tag>", color = subtle, fontSize = 11.sp)
            }
        }
    }
}
