package com.jayveerraj.pdfreader.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.size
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
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.geometry.Size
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
import com.jayveerraj.pdfreader.PageTheme
import com.jayveerraj.pdfreader.PdfFile
import com.jayveerraj.pdfreader.R
import com.jayveerraj.pdfreader.renderWidth
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

private const val MIN_ZOOM = 1f
private const val MAX_ZOOM = 5f
private const val DOUBLE_TAP_ZOOM = 2.5f
private val MatchColor = Color(0x66FFD54F)
private val CurrentMatchColor = Color(0x99FF8F00)

/** One search match: its page and its areas on the page, in PDF points. */
private class SearchMatch(val page: Int, val areas: List<RectF>)

/** Maps white paper to the theme's paper colour and black text to its ink colour, keeping other colours in between. */
private fun PageTheme.colorFilter(): ColorFilter? {
    if (this == PageTheme.Light) return null
    fun channel(shift: Int): Pair<Float, Float> {
        val p = (paper shr shift and 0xFF).toFloat()
        val i = (ink shr shift and 0xFF).toFloat()
        return (p - i) / 255f to i
    }
    val (rs, ro) = channel(16)
    val (gs, go) = channel(8)
    val (bs, bo) = channel(0)
    return ColorFilter.colorMatrix(
        ColorMatrix(
            floatArrayOf(
                rs, 0f, 0f, 0f, ro,
                0f, gs, 0f, 0f, go,
                0f, 0f, bs, 0f, bo,
                0f, 0f, 0f, 1f, 0f,
            ),
        ),
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ViewerScreen(
    document: OpenDocument,
    theme: PageTheme,
    onThemeChange: (PageTheme) -> Unit,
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
    val colorFilter = remember(theme) { theme.colorFilter() }

    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val matches = remember { mutableStateListOf<SearchMatch>() }
    var currentMatch by remember { mutableIntStateOf(-1) }
    var searching by remember { mutableStateOf(false) }
    var searchedFor by remember { mutableStateOf<String?>(null) }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    val matchesByPage by remember { derivedStateOf { matches.withIndex().groupBy { it.value.page } } }

    LaunchedEffect(currentPage) { onPageChange(currentPage) }
    HideSystemBars(hidden = !barsVisible && !searchOpen)

    /** Scrolls so that match [index] is in the upper part of the screen. */
    fun showMatch(index: Int) {
        val match = matches.getOrNull(index) ?: return
        currentMatch = index
        val size = file.pageSizes[match.page]
        val viewport = listState.layoutInfo.viewportSize
        val pageHeight = viewport.width.toFloat() * size.height / size.width
        val top = match.areas.minOf { it.top } / size.height * pageHeight
        scope.launch { listState.scrollToItem(match.page, (top - viewport.height / 3f).roundToInt().coerceAtLeast(0)) }
    }

    fun search(text: String) {
        searchJob?.cancel()
        matches.clear()
        currentMatch = -1
        searchedFor = null
        if (text.isBlank()) return
        searchJob = scope.launch {
            searching = true
            try {
                // Starts at the current page and wraps around, so the nearest match is found first.
                val start = currentPage
                for (step in 0 until file.pageCount) {
                    val page = (start + step) % file.pageCount
                    file.search(page, text).forEach { matches.add(SearchMatch(page, it)) }
                    if (currentMatch < 0 && matches.isNotEmpty()) showMatch(0)
                }
                searchedFor = text
            } finally {
                searching = false
            }
        }
    }

    fun closeSearch() {
        searchJob?.cancel()
        searchOpen = false
        query = ""
        matches.clear()
        currentMatch = -1
        searchedFor = null
    }

    BackHandler(enabled = searchOpen) { closeSearch() }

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
            .background(Color(theme.background))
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
                    val pageMatches = matchesByPage[index].orEmpty()
                    PdfPage(
                        file = file,
                        index = index,
                        targetWidth = pageWidthPx,
                        theme = theme,
                        colorFilter = colorFilter,
                        matches = pageMatches.map { it.value.areas },
                        currentMatch = pageMatches.firstOrNull { it.index == currentMatch }?.value?.areas,
                    )
                }
            }
        }

        AnimatedVisibility(visible = searchOpen, enter = fadeIn(), exit = fadeOut()) {
            SearchBar(
                query = query,
                onQueryChange = { query = it },
                onSearch = { search(query) },
                searching = searching,
                matchCount = matches.size,
                currentMatch = currentMatch,
                noMatches = searchedFor != null && searchedFor == query && matches.isEmpty(),
                onPrevious = { if (matches.isNotEmpty()) showMatch((currentMatch - 1 + matches.size) % matches.size) },
                onNext = { if (matches.isNotEmpty()) showMatch((currentMatch + 1) % matches.size) },
                onClose = { closeSearch() },
            )
        }

        AnimatedVisibility(visible = barsVisible && !searchOpen, enter = fadeIn(), exit = fadeOut()) {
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
                        if (file.canSearch) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.search)) },
                                onClick = {
                                    menuOpen = false
                                    searchOpen = true
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.go_to_page)) },
                            onClick = {
                                menuOpen = false
                                goToOpen = true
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
                        HorizontalDivider()
                        Text(
                            stringResource(R.string.theme),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                        PageTheme.entries.forEach { option ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            when (option) {
                                                PageTheme.Light -> R.string.theme_light
                                                PageTheme.Paper -> R.string.theme_paper
                                                PageTheme.Sepia -> R.string.theme_sepia
                                                PageTheme.Dark -> R.string.theme_dark
                                            },
                                        ),
                                    )
                                },
                                trailingIcon = { if (theme == option) Icon(Icons.Filled.Check, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    onThemeChange(option)
                                },
                            )
                        }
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
private fun PdfPage(
    file: PdfFile,
    index: Int,
    targetWidth: Int,
    theme: PageTheme,
    colorFilter: ColorFilter?,
    matches: List<List<RectF>>,
    currentMatch: List<RectF>?,
) {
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
            .background(Color(theme.paper)),
    ) {
        bitmap?.let {
            val image = remember(it) { it.asImageBitmap() }
            Image(
                image,
                contentDescription = stringResource(R.string.page_n, index + 1),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds,
                colorFilter = colorFilter,
            )
        }
        if (matches.isNotEmpty()) {
            Canvas(Modifier.fillMaxSize()) {
                val scale = drawContext.size.width / file.pageSizes[index].width
                matches.forEach { areas ->
                    val color = if (areas === currentMatch) CurrentMatchColor else MatchColor
                    areas.forEach { area ->
                        drawRect(color, Offset(area.left * scale, area.top * scale), Size(area.width() * scale, area.height() * scale))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    searching: Boolean,
    matchCount: Int,
    currentMatch: Int,
    noMatches: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TopAppBar(
        title = {
            TextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text(stringResource(R.string.search_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.close_search))
            }
        },
        actions = {
            when {
                searching && matchCount == 0 -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                noMatches -> Text(stringResource(R.string.search_none), style = MaterialTheme.typography.labelLarge)
                matchCount > 0 -> Text(
                    stringResource(R.string.search_count, currentMatch + 1, matchCount),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            IconButton(onClick = onPrevious, enabled = matchCount > 0) {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = stringResource(R.string.previous_match))
            }
            IconButton(onClick = onNext, enabled = matchCount > 0) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = stringResource(R.string.next_match))
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
        ),
    )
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
