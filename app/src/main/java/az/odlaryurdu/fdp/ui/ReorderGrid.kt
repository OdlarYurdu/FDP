package az.odlaryurdu.fdp.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import az.odlaryurdu.fdp.R
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val PADDING = 16.dp

/**
 * Pages or pictures that change places when one is held and dragged. While dragging only what is shown changes.
 * @param version something that is different after every change of [items]
 * @param onMove called when the item is dropped: where it was and where it is to go
 * @param cell draws an item and gives the modifier to its outermost part
 */
@Composable
fun <T : Any> ReorderGrid(
    items: List<T>, version: Any?, state: LazyGridState, tag: String, modifier: Modifier, onMove: (Int, Int) -> Unit, key: (T) -> Any = { it },
    cell: @Composable (Int, T, Modifier) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    var order by remember(version) { mutableStateOf(items) }
    var dragged by remember { mutableStateOf<Any?>(null) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    var grip by remember { mutableStateOf(Offset.Zero) }
    val move by rememberUpdatedState(onMove)
    val earlier = stringResource(R.string.move_earlier)
    val later = stringResource(R.string.move_later)

    // Items know their places without the padding around all of them.
    val padding = with(LocalDensity.current) { PADDING.toPx() }
    fun itemAt(p: Offset) = state.layoutInfo.visibleItemsInfo.firstOrNull {
        val x = p.x - padding - it.offset.x
        val y = p.y - padding - it.offset.y
        x >= 0 && x < it.size.width && y >= 0 && y < it.size.height
    }

    fun follow() {
        val from = order.indexOfFirst { key(it) == dragged }
        val to = itemAt(finger)?.index
        if (from >= 0 && to != null && to != from && to < order.size) order = order.toMutableList().apply { add(to, removeAt(from)) }
    }

    LazyVerticalGrid(
        GridCells.Adaptive(112.dp), modifier.fillMaxWidth().testTag(tag).pointerInput(version) {
            val edge = 72.dp.toPx()
            detectDragGesturesAfterLongPress(
                onDragStart = { p ->
                    itemAt(p)?.let {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        dragged = key(order[it.index])
                        finger = p
                        grip = p - Offset(it.offset.x.toFloat(), it.offset.y.toFloat())
                        // Near an edge the list goes on by itself for as long as the finger stays there: there may be hundreds of items.
                        scope.launch {
                            while (isActive && dragged != null) {
                                androidx.compose.runtime.withFrameNanos { }
                                val over = if (finger.y < edge) finger.y - edge else if (finger.y > size.height - edge) finger.y - size.height + edge else 0f
                                if (over != 0f) {
                                    state.scrollBy(over / 4)
                                    follow()
                                }
                            }
                        }
                    }
                },
                onDrag = { change, d ->
                    change.consume()
                    finger += d
                    follow()
                },
                onDragEnd = {
                    val from = items.indexOfFirst { key(it) == dragged }
                    val to = order.indexOfFirst { key(it) == dragged }
                    dragged = null
                    if (from >= 0 && to >= 0 && to != from) move(from, to)
                },
                onDragCancel = { dragged = null; order = items },
            )
        },
        state, PaddingValues(PADDING), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(order, key = { _, item -> key(item) }) { i, item ->
            val lifted = key(item) == dragged
            val scale by animateFloatAsState(if (lifted) 1.06f else 1f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium), label = "lift")
            cell(
                i, item,
                // Who cannot drag moves by one place at a time.
                Modifier.semantics {
                    customActions = listOfNotNull(
                        CustomAccessibilityAction(earlier) { move(i, i - 1); true }.takeIf { i > 0 },
                        CustomAccessibilityAction(later) { move(i, i + 1); true }.takeIf { i < order.lastIndex },
                    )
                }.then(if (lifted) Modifier else Modifier.animateItem()).zIndex(if (lifted) 1f else 0f).graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    if (lifted) {
                        // Follow the finger, wherever the grid has put the item meanwhile.
                        state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key(item) }?.let {
                            translationX = finger.x - grip.x - it.offset.x
                            translationY = finger.y - grip.y - it.offset.y
                        }
                        shadowElevation = 12f
                    }
                },
            )
        }
    }
}
