package com.dvplayer.ui.tv

import androidx.compose.foundation.focusable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val TvLongPressHoldMs: Long = 500L

enum class TvLongPressState { Idle, Holding, Fired }

enum class TvLongPressEvent { Pressed, Timeout, Released, Cancelled }

data class TvLongPressResult(
    val state: TvLongPressState,
    val consumed: Boolean,
    val trigger: Boolean,
)

/**
 * 标题长按三态机（纯 Kotlin，不依赖 Compose / Android）：
 * - Idle + OK/Enter 按下 → Holding（启动外部 500ms 计时）；
 * - Holding + 超时到点 → Fired 并触发恰好一次回调，后续 repeat 按下忽略；
 * - Holding / Fired + 抬起 → 消费 UP 回 Idle（前者短按静默，后者阻止合成 click）；
 * - 失焦 / 外部取消（Cancelled）→ 回 Idle，之后的迟到超时不触发；
 * - 已有隐私流程打开（enabled = false）时按下不进入 Holding、不触发。
 */
class TvLongPressStateMachine {
    var state: TvLongPressState = TvLongPressState.Idle
        private set

    fun handle(event: TvLongPressEvent, enabled: Boolean = true): TvLongPressResult {
        when (event) {
            TvLongPressEvent.Pressed -> {
                if (!enabled) return result(consumed = false, trigger = false)
                if (state == TvLongPressState.Idle) state = TvLongPressState.Holding
                return result(consumed = true, trigger = false)
            }
            TvLongPressEvent.Timeout -> {
                if (state == TvLongPressState.Holding) {
                    state = TvLongPressState.Fired
                    return result(consumed = true, trigger = true)
                }
                return result(consumed = false, trigger = false)
            }
            TvLongPressEvent.Released -> {
                if (state == TvLongPressState.Idle) return result(consumed = false, trigger = false)
                state = TvLongPressState.Idle
                return result(consumed = true, trigger = false)
            }
            TvLongPressEvent.Cancelled -> {
                state = TvLongPressState.Idle
                return result(consumed = false, trigger = false)
            }
        }
    }

    private fun result(consumed: Boolean, trigger: Boolean) =
        TvLongPressResult(state = state, consumed = consumed, trigger = trigger)
}

/**
 * TV 标题长按修饰符：自身 `.focusable()` 带可见焦点环，只消费 OK/Enter（DPAD 中心与回车）
 * 的 down/up，方向键一律返回 false 透传；按下启动协程 `delay(500)` 计时，到点触发一次
 * [onTrigger]，500ms 前松开、焦点移走、组件移除或 [enabled] 翻 false 都取消计时。
 */
@Composable
fun Modifier.tvPrivateLongPress(
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null,
    onTrigger: () -> Unit,
): Modifier {
    val machine = remember { TvLongPressStateMachine() }
    var timerJob by remember { mutableStateOf<Job?>(null) }
    var focused by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val currentOnTrigger by rememberUpdatedState(onTrigger)
    val shape = RoundedCornerShape(8.dp)

    LaunchedEffect(enabled) {
        if (!enabled) {
            timerJob?.cancel()
            timerJob = null
            machine.handle(TvLongPressEvent.Cancelled)
        }
    }
    DisposableEffect(Unit) {
        onDispose { timerJob?.cancel() }
    }

    return this
        .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
        .onFocusChanged { focusState ->
            focused = focusState.isFocused
            if (!focusState.isFocused) {
                timerJob?.cancel()
                timerJob = null
                machine.handle(TvLongPressEvent.Cancelled)
            }
        }
        .onPreviewKeyEvent { event ->
            if (event.key != Key.DirectionCenter && event.key != Key.Enter) {
                return@onPreviewKeyEvent false
            }
            when (event.type) {
                KeyEventType.KeyDown -> {
                    val previous = machine.state
                    val result = machine.handle(TvLongPressEvent.Pressed, enabled = enabled)
                    if (previous == TvLongPressState.Idle && result.state == TvLongPressState.Holding) {
                        timerJob?.cancel()
                        timerJob = scope.launch {
                            delay(TvLongPressHoldMs)
                            val fired = machine.handle(TvLongPressEvent.Timeout)
                            if (fired.trigger) currentOnTrigger()
                        }
                    }
                    result.consumed
                }
                KeyEventType.KeyUp -> {
                    timerJob?.cancel()
                    timerJob = null
                    machine.handle(TvLongPressEvent.Released).consumed
                }
                else -> false
            }
        }
        .focusable()
        .tvFocusRing(focused, shape)
}
