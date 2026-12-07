package app.hermob.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.hermob.android.R
import app.hermob.core.markdown.Markdown
import app.hermob.core.markdown.MdBlock
import app.hermob.core.markdown.MdSpan

/**
 * Renders a reply as native text. Nothing here loads a URL: a link only calls [onLink], and the
 * caller asks the user before anything leaves the app.
 */
@Composable
internal fun MarkdownView(text: String, color: Color, onLink: (String) -> Unit, modifier: Modifier = Modifier) {
    val blocks = remember(text) { Markdown.parse(text) }
    val linkColor = MaterialTheme.colorScheme.primary
    val codeBackground = MaterialTheme.colorScheme.surfaceContainerHigh
    val body = MaterialTheme.typography.bodyLarge.copy(color = color)

    @Composable
    fun spans(spans: List<MdSpan>, style: TextStyle = body) =
        Text(remember(spans, linkColor) { annotate(spans, linkColor, codeBackground, onLink) }, style = style)

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (block in blocks) {
            when (block) {
                is MdBlock.Paragraph -> spans(block.spans)
                is MdBlock.Heading -> spans(
                    block.spans,
                    when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    }.copy(color = color, fontWeight = FontWeight.Bold),
                )
                is MdBlock.ListItem -> Row(Modifier.padding(start = (block.indent * 16).dp)) {
                    Text(block.marker, style = body, modifier = Modifier.width(24.dp))
                    spans(block.spans)
                }
                is MdBlock.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
                    Box(Modifier.padding(start = 10.dp)) { spans(block.spans, body.copy(fontStyle = FontStyle.Italic)) }
                }
                is MdBlock.CodeBlock -> CodeBlock(block)
                is MdBlock.Table -> TableBlock(block, body, linkColor, codeBackground, onLink)
                MdBlock.Rule -> HorizontalDivider()
            }
        }
    }
}

@Composable
private fun CodeBlock(block: MdBlock.CodeBlock) {
    val clipboard = LocalClipboardManager.current
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(14.dp)),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(block.language ?: stringResource(R.string.code_label), style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            // Copies the exact text between the fences.
            TextButton(onClick = { clipboard.setText(AnnotatedString(block.code)) }) { Text(stringResource(R.string.action_copy_code)) }
        }
        Text(
            block.code,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodyMedium,
            softWrap = false,
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
        )
    }
}

@Composable
private fun TableBlock(table: MdBlock.Table, body: TextStyle, linkColor: Color, codeBackground: Color, onLink: (String) -> Unit) {
    // Column by column, each as wide as its widest cell, one line per cell so rows line up.
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        for (c in table.header.indices) {
            Column(Modifier.width(IntrinsicSize.Max)) {
                Text(
                    annotate(table.header[c], linkColor, codeBackground, onLink),
                    style = body.copy(fontWeight = FontWeight.Bold), softWrap = false, maxLines = 1,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
                HorizontalDivider()
                for (row in table.rows) {
                    Text(
                        annotate(row[c], linkColor, codeBackground, onLink),
                        style = body, softWrap = false, maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

private fun annotate(spans: List<MdSpan>, linkColor: Color, codeBackground: Color, onLink: (String) -> Unit): AnnotatedString =
    buildAnnotatedString {
        for (span in spans) {
            val style = SpanStyle(
                fontWeight = if (span.bold) FontWeight.Bold else null,
                fontStyle = if (span.italic) FontStyle.Italic else null,
                fontFamily = if (span.code) FontFamily.Monospace else null,
                background = if (span.code) codeBackground else Color.Unspecified,
                textDecoration = when {
                    span.link != null -> TextDecoration.Underline
                    span.strike -> TextDecoration.LineThrough
                    else -> null
                },
                color = if (span.link != null) linkColor else Color.Unspecified,
            )
            val url = span.link
            if (url == null) withStyle(style) { append(span.text) }
            else withLink(LinkAnnotation.Clickable(url) { onLink(url) }) { withStyle(style) { append(span.text) } }
        }
    }
