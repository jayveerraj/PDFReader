package com.jayveerraj.pdfreader.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.jayveerraj.pdfreader.OpenDocument
import com.jayveerraj.pdfreader.PdfFile
import com.jayveerraj.pdfreader.R
import com.jayveerraj.pdfreader.renderWidth
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

private const val MIN_ZOOM = 1f
private const val MAX_ZOOM = 5f
private const val DOUBLE_TAP_ZOOM = 2.5f
private val DayBackground = Color(0xFFE4E4E4)
private val NightBackground = Color(0xFF121212)

/** Turns white paper black and black text light grey-white, keeping the page readable at night. */
private val InvertColors = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        ),
    ),
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ViewerScreen(
    document: OpenDocument,
    nightMode: Boolean,
    onToggleNightMode: () -> Unit,
    onPageChange: (Int) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val file = document.file
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = document.startPage)
    val horizontal = rememberScrollState()
    val scope = rememberCoroutineScope()
    // zoom is the committed level the pages are laid out at; pinch is the extra scale shown while fingers are down.
    var zoom by remember { mutableFloatStateOf(1f) }
    var pinch by remember { mutableFloatStateOf(1f) }
    var pinchCenter by remember { mutableStateOf(Offset.Zero) }
    var barsVisible by remember { mutableStateOf(true) }
    var menuOpen by remember { mutableStateOf(false) }
    var goToOpen by remember { mutableStateOf(false) }
    val currentPage by remember { derivedStateOf { pageAtCenter(listState) } }

    LaunchedEffect(currentPage) { onPageChange(currentPage) }
    HideSystemBars(hidden = !barsVisible)

    /** Changes the zoom level, keeping the point under [focus] (in screen pixels) in place. */
    fun zoomTo(target: Float, focus: Offset) {
        val newZoom = target.coerceIn(MIN_ZOOM, MAX_ZOOM).let { if (it < 1.05f) 1f else it }
        pinch = 1f
        val ratio = newZoom / zoom
        if (ratio == 1f) return
        val oldMaxScroll = horizontal.maxValue
        val offsetInItem = listState.firstVisibleItemScrollOffset
        val horizontalTarget = (horizontal.value + focus.x) * ratio - focus.x
        val verticalDelta = (offsetInItem + focus.y) * ratio - focus.y - offsetInItem
        zoom = newZoom
        scope.launch {
            // Wait until the pages have been laid out at the new size before scrolling.
            withTimeoutOrNull(1000) { snapshotFlow { horizontal.maxValue }.first { it != oldMaxScroll } }
            horizontal.scrollTo(horizontalTarget.roundToInt())
            listState.scrollBy(verticalDelta)
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(if (nightMode) NightBackground else DayBackground)
            .clipToBounds()
            .pointerInput(Unit) {
                detectPinch(
                    onPinch = { factor, centroid ->
                        if (pinch == 1f) pinchCenter = centroid
                        pinch = (pinch * factor).coerceIn(MIN_ZOOM / zoom, MAX_ZOOM / zoom)
                    },
                    onEnd = { zoomTo(zoom * pinch, pinchCenter) },
                )
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { barsVisible = !barsVisible },
                    onDoubleTap = { zoomTo(if (zoom > 1f) 1f else DOUBLE_TAP_ZOOM, it) },
                )
            },
    ) {
        val pageWidthPx = (constraints.maxWidth * zoom).roundToInt()
        val pageWidth = maxWidth * zoom
        val insets = WindowInsets.systemBarsIgnoringVisibility.asPaddingValues()
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = pinch
                    scaleY = pinch
                    if (size.width > 0f && size.height > 0f) {
                        transformOrigin = TransformOrigin(pinchCenter.x / size.width, pinchCenter.y / size.height)
                    }
                }
                .horizontalScroll(horizontal, enabled = zoom > 1f),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.width(pageWidth).fillMaxHeight(),
                contentPadding = PaddingValues(
                    top = insets.calculateTopPadding() + 64.dp,
                    bottom = insets.calculateBottomPadding() + 16.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(file.pageCount, key = { it }) { index ->
                    PdfPage(file, index, pageWidthPx, nightMode)
                }
            }
        }

        AnimatedVisibility(visible = barsVisible, enter = fadeIn(), exit = fadeOut()) {
            TopAppBar(
                title = { Text(document.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                actions = {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.more))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.go_to_page)) },
                            onClick = {
                                menuOpen = false
                                goToOpen = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.night_mode)) },
                            trailingIcon = { if (nightMode) Icon(Icons.Filled.Check, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onToggleNightMode()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.fit_width)) },
                            enabled = zoom > 1f,
                            onClick = {
                                menuOpen = false
                                zoomTo(1f, Offset.Zero)
                            },
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                ),
            )
        }

        AnimatedVisibility(
            visible = barsVisible || listState.isScrollInProgress,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = insets.calculateBottomPadding() + 16.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.85f),
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            ) {
                Text(
                    stringResource(R.string.page_counter, currentPage + 1, file.pageCount),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier
                        .clickable { goToOpen = true }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }

    if (goToOpen) {
        GoToPageDialog(
            pageCount = file.pageCount,
            onGo = { page ->
                goToOpen = false
                scope.launch { listState.scrollToItem(page) }
            },
            onDismiss = { goToOpen = false },
        )
    }
}

@Composable
private fun PdfPage(file: PdfFile, index: Int, targetWidth: Int, nightMode: Boolean) {
    val size = file.pageSizes[index]
    val width = renderWidth(targetWidth, size.width, size.height)
    // Keeps showing the previous drawing (for example at the old zoom level) until the new one is ready.
    var bitmap by remember { mutableStateOf<Bitmap?>(file.cached(index, width)) }
    LaunchedEffect(width) {
        file.render(index, width)?.let { bitmap = it }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(size.width.toFloat() / size.height)
            .background(if (nightMode) Color.Black else Color.White),
    ) {
        bitmap?.let {
            val image = remember(it) { it.asImageBitmap() }
            Image(
                image,
                contentDescription = stringResource(R.string.page_n, index + 1),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds,
                colorFilter = if (nightMode) InvertColors else null,
            )
        }
    }
}

@Composable
private fun GoToPageDialog(pageCount: Int, onGo: (Int) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val page = text.toIntOrNull()?.takeIf { it in 1..pageCount }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.go_to_page)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { value -> text = value.filter(Char::isDigit).take(6) },
                label = { Text(stringResource(R.string.page_number_hint, pageCount)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { page?.let { onGo(it - 1) } }),
                modifier = Modifier.focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = { page?.let { onGo(it - 1) } }, enabled = page != null) {
                Text(stringResource(R.string.go))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** The page in the middle of the screen. */
private fun pageAtCenter(state: LazyListState): Int {
    val info = state.layoutInfo
    val center = (info.viewportStartOffset + info.viewportEndOffset) / 2
    return info.visibleItemsInfo.firstOrNull { it.offset <= center && it.offset + it.size >= center }?.index
        ?: state.firstVisibleItemIndex
}

/**
 * Two-finger zoom. Runs before the page list sees the touches, and takes them over once a second
 * finger is down, so the list doesn't scroll while zooming. One-finger touches pass through.
 */
private suspend fun PointerInputScope.detectPinch(onPinch: (factor: Float, centroid: Offset) -> Unit, onEnd: () -> Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var pinching = false
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) {
                pinching = true
                val factor = event.calculateZoom()
                if (factor != 1f) onPinch(factor, event.calculateCentroid(useCurrent = true))
            }
            if (pinching) event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
        if (pinching) onEnd()
    }
}

/** Full-screen reading: hides the status and navigation bars; a swipe from the edge shows them for a moment. */
@Composable
private fun HideSystemBars(hidden: Boolean) {
    val view = LocalView.current
    DisposableEffect(hidden) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        if (controller != null) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (hidden) controller.hide(WindowInsetsCompat.Type.systemBars()) else controller.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
