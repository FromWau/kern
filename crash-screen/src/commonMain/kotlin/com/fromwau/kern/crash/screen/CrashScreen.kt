package com.fromwau.kern.crash.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.fromwau.kern.text.takeWhole
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** Renders when the app crashed. A test gives its own, as the local time depends on the machine's zone. */
internal val LocalTimeText = staticCompositionLocalOf<(Instant) -> String> { localTime }

/**
 * Shows [report] to the user of the app that crashed: what happened, the whole report to scroll and select, and the
 * buttons. It fills the space it gets, keeps clear of the system bars, and draws in the `MaterialTheme` around it.
 *
 * ```kotlin
 * MaterialTheme {
 *     CrashScreen(report, onRestart = ::restartApp, onClose = ::exitApplication)
 * }
 * ```
 *
 * @param onRestart called when the user wants the app started again. There is no such button where it is null.
 * @param onClose called when the user is done with the report. There is no such button where it is null.
 * @param closeLabel what the button for [onClose] reads, such as `Continue` where the app goes on behind it.
 * @param onCopy copies the report's text, which it is given, and returns whether that worked; the button then says so.
 *   Null copies to the system's clipboard, so pass this where your app has a clipboard of its own, even one it
 *   provides as Compose's `LocalClipboard`. A throw from it is not caught.
 */
@Composable
public fun CrashScreen(
    report: CrashReport,
    modifier: Modifier = Modifier,
    onRestart: (() -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    closeLabel: String = "Quit",
    onCopy: (suspend (String) -> Boolean)? = null,
) {
    val timeText = LocalTimeText.current
    val text = remember(report, timeText) { report.text(timeText) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = modifier
            .fillMaxSize()
            // The list hears only the keys pressed while it has the focus itself, not while a button has it.
            .onKeyEvent { event ->
                if (event.isScroll) {
                    val _ = scope.launch { listState.scrollOn(event.key) }
                }
                event.isScroll
            },
    ) {
        Box(
            contentAlignment = Alignment.TopCenter,
            modifier = Modifier
                .safeDrawingPadding()
                .padding(16.dp),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .widthIn(max = MaxContentWidth)
                    .fillMaxSize(),
            ) {
                ScrollingReport(
                    report = report,
                    text = text,
                    listState = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // The filled button is the way back into the app: Restart, or else the closing one.
                    if (onRestart != null) {
                        Button(onClick = onRestart) {
                            Text("Restart")
                        }
                    } else if (onClose != null) {
                        Button(onClick = onClose) {
                            Text(closeLabel)
                        }
                    }

                    CopyButton(text, onCopy)

                    if (onRestart != null && onClose != null) {
                        OutlinedButton(onClick = onClose) {
                            Text(closeLabel)
                        }
                    }
                }
            }
        }
    }
}

private val ScrollKeys = setOf(Key.PageUp, Key.PageDown, Key.MoveHome, Key.MoveEnd)

private val KeyEvent.isScroll: Boolean
    get() = type == KeyEventType.KeyDown && key in ScrollKeys && !isCtrlPressed && !isAltPressed && !isMetaPressed

/** Scrolls as [key], one of [ScrollKeys], asks for. */
private suspend fun LazyListState.scrollOn(key: Key) {
    val page = layoutInfo.viewportSize.height.toFloat()
    when (key) {
        Key.PageUp -> {
            val _ = scrollBy(-page)
        }

        Key.PageDown -> {
            val _ = scrollBy(page)
        }

        Key.MoveHome -> scrollToItem(0)

        Key.MoveEnd -> {
            scrollToItem(layoutInfo.totalItemsCount - 1)
            // That shows the start of the last item, which may be taller than the list.
            val _ = scrollBy(layoutInfo.visibleItemsInfo.sumOf { it.size }.toFloat())
        }
    }
}

/** What happened, then the whole [text] in a box. All of it scrolls, so large fonts never squeeze the box away. */
@Composable
private fun ScrollingReport(
    report: CrashReport,
    text: String,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    // One Text of the whole report is laid out at once, and can get taller than Compose can measure.
    val blocks = remember(text) { text.replace("\t", "    ").textBlocks() }

    SelectionContainer(modifier) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Headline(report)
            }

            itemsIndexed(blocks) { index, block ->
                ReportBlock(
                    block = block,
                    isFirst = index == 0,
                    isLast = index == blocks.lastIndex,
                )
            }
        }
    }
}

@Composable
private fun Headline(report: CrashReport) {
    val timeText = LocalTimeText.current
    val time = remember(report, timeText) { report.timeOrNull(timeText) }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(bottom = 12.dp),
    ) {
        Text(
            text = "${report.app} stopped because of a bug",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { heading() },
        )

        Text(
            text = listOfNotNull(report.type, report.message)
                .joinToString(": ")
                .shortened(),
            style = MaterialTheme.typography.bodyLarge,
        )

        report.where?.let { where ->
            Text(
                text = "at $where",
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = MonospaceFont,
            )
        }

        if (time != null) {
            Text(
                text = "on $time",
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = MonospaceFont,
            )
        }
    }
}

/** One of the blocks that stand without a gap below each other and together look like one box. */
@Composable
private fun ReportBlock(
    block: String,
    isFirst: Boolean,
    isLast: Boolean,
) {
    val corners = MaterialTheme.shapes.small
    val square = CornerSize(0.dp)
    val shape = corners.copy(
        topStart = if (isFirst) corners.topStart else square,
        topEnd = if (isFirst) corners.topEnd else square,
        bottomEnd = if (isLast) corners.bottomEnd else square,
        bottomStart = if (isLast) corners.bottomStart else square,
    )

    Text(
        text = block,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = MonospaceFont,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, shape)
            .padding(
                start = 12.dp,
                top = if (isFirst) 12.dp else 0.dp,
                end = 12.dp,
                bottom = if (isLast) 12.dp else 0.dp,
            ),
    )
}

@Composable
private fun CopyButton(
    text: String,
    onCopy: (suspend (String) -> Boolean)?,
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var shown by remember(text) { mutableStateOf(CopyLabel.Ready) }
    var lastCopy by remember(text) { mutableStateOf<Job?>(null) }

    OutlinedButton(
        onClick = {
            val isRepeated = lastCopy != null
            lastCopy?.cancel()
            shown = CopyLabel.Ready
            // Undispatched: a browser may refuse to write to the clipboard unless a click came just before.
            lastCopy = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val worked = if (onCopy != null) onCopy(text) else clipboard.putText(text)
                // The same outcome again would look like a dead button.
                if (isRepeated) delay(REPEATED_COPY_PAUSE)
                shown = if (worked) CopyLabel.Copied else CopyLabel.Failed
            }
        },
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        // As wide as the widest label, or Quit would move under the pointer after a copy.
        Box(contentAlignment = Alignment.Center) {
            CopyLabel.entries.forEach { label ->
                Text(
                    text = label.text,
                    modifier = if (label == shown) Modifier else Modifier.alpha(0f).clearAndSetSemantics {},
                )
            }
        }
    }
}

private enum class CopyLabel(val text: String) {
    Ready("Copy report"),
    Copied("Copied"),
    Failed("Not copied"),
}

private val REPEATED_COPY_PAUSE = 400.milliseconds

/** A message can be of any length, and the box below the headline has all of it. */
private fun String.shortened(): String =
    if (length <= MAX_HEADLINE_CHARS) this else takeWhole(MAX_HEADLINE_CHARS) + "..."

private const val MAX_HEADLINE_CHARS = 500

/** Wide enough for a line of a trace, and no wider, so the eye finds the next line in a large window. */
private val MaxContentWidth = 960.dp
