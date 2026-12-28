package com.dvplayer.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import com.dvplayer.data.trakt.TraktPanelState
import com.dvplayer.design.DvToasts
import com.dvplayer.design.DvTheme
import kotlinx.coroutines.launch

/**
 * 详情页 Trakt 弹层：评分 / 待看 / 收藏（与 macOS `TraktPanel` 同一份语义，
 * TV 版走焦点弹层）。
 *
 * 匹配到条目时三行可聚焦操作（上下键移焦、OK 触发）：
 * - 评分：OK 开 1–10 单选卡（含「清除评分」）；
 * - 待看 / 收藏：OK 切换（写入中置灰不吃键）。
 * 没匹配到 / 未登录只有一行提示 + 「取消」。BACK 逐层收（本弹层自己的
 * BackHandler，与 TvPickerCard 同惯例）。
 */
@Composable
fun TvTraktDialog(
    panel: TraktPanelState,
    /** 「没找到」提示用的片名。 */
    title: String,
    onDismiss: () -> Unit,
) {
    val palette = DvTheme.palette
    val scope = rememberCoroutineScope()
    BackHandler(enabled = true) { onDismiss() }

    fun toast(work: suspend () -> Unit, success: String) {
        scope.launch {
            runCatching { work() }
                .onSuccess { DvToasts.show(success) }
                .onFailure { DvToasts.show("Trakt：${it.message}") }
        }
    }

    val match = panel.match
    val matched = !panel.loading && panel.error == null && match != null
    // 焦点目标：匹配到 = 评分 / 待看 / 收藏 / 取消 四个；否则只有取消。
    val actionCount = if (matched) 3 else 0
    val totalCount = actionCount + 1
    var focusedIndex by remember(matched) { mutableStateOf(0) }
    val rowFocus = remember(matched) { List(actionCount) { FocusRequester() } }
    val cancelFocus = remember { FocusRequester() }
    // 评分单选卡开着时主弹层让出焦点；关掉后焦点回评分行。
    var ratingPickerOpen by remember { mutableStateOf(false) }

    fun request(index: Int) {
        runCatching {
            if (index >= actionCount) cancelFocus.requestFocus()
            else rowFocus[index].requestFocus()
        }
    }

    // 初始焦点：未匹配到只有「取消」；匹配完成后落第一个操作行（评分）。
    LaunchedEffect(matched) { request(focusedIndex) }
    LaunchedEffect(ratingPickerOpen) {
        if (!ratingPickerOpen) request(focusedIndex)
    }

    DialogShell {
        Column(
            Modifier
                .widthIn(max = 460.dp)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionUp -> {
                            val target = focusedIndex - 1
                            if (target >= 0 && target != focusedIndex) {
                                focusedIndex = target
                                request(target)
                            }
                            true
                        }
                        Key.DirectionDown -> {
                            val target = focusedIndex + 1
                            if (target < totalCount && target != focusedIndex) {
                                focusedIndex = target
                                request(target)
                            }
                            true
                        }
                        // 单列卡片没有横向目标：左右键吃掉，焦点不跑回页面。
                        Key.DirectionLeft, Key.DirectionRight -> true
                        else -> false
                    }
                },
        ) {
            Text(
                "Trakt",
                color = palette.text,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(10.dp))

            when {
                panel.loading -> {
                    Text("正在匹配…", color = palette.faint, fontSize = 13.sp)
                }

                panel.error != null -> {
                    Text(panel.error!!, color = palette.faint, fontSize = 13.sp)
                }

                match == null -> {
                    Text(
                        "Trakt 上没有找到「$title」，不挂载。",
                        color = palette.faint,
                        fontSize = 13.sp,
                    )
                }

                else -> {
                    Text(
                        match.title + (match.year?.let { "（$it）" } ?: ""),
                        color = palette.faint,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(12.dp))
                    TvTraktActionRow(
                        label = "评分",
                        value = panel.rating?.let { "$it / 10" } ?: "未评分",
                        focusRequester = rowFocus[0],
                        onFocusChanged = { focused ->
                            if (focused) focusedIndex = 0
                        },
                        onClick = { ratingPickerOpen = true },
                    )
                    Spacer(Modifier.height(8.dp))
                    TvTraktActionRow(
                        label = "待看",
                        value = if (panel.inWatchlist) "已加入" else "未加入",
                        focusRequester = rowFocus[1],
                        onFocusChanged = { focused ->
                            if (focused) focusedIndex = 1
                        },
                        onClick = {
                            if (!panel.busy) {
                                val next = !panel.inWatchlist
                                toast(
                                    { panel.setWatchlist(next) },
                                    if (next) "已加入 Trakt 待看" else "已从 Trakt 待看移除",
                                )
                            }
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    TvTraktActionRow(
                        label = "收藏",
                        value = if (panel.inCollection) "已加入" else "未加入",
                        focusRequester = rowFocus[2],
                        onFocusChanged = { focused ->
                            if (focused) focusedIndex = 2
                        },
                        onClick = {
                            if (!panel.busy) {
                                val next = !panel.inCollection
                                toast(
                                    { panel.setCollection(next) },
                                    if (next) "已加入 Trakt 收藏" else "已从 Trakt 收藏移除",
                                )
                            }
                        },
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            TvDialogButton(
                text = "取消",
                focusRequester = cancelFocus,
                onClick = onDismiss,
                modifier = Modifier.onFocusChanged { state ->
                    if (state.isFocused) focusedIndex = actionCount
                },
            )
        }
    }

    // 评分单选卡：1–10 + 清除评分（已评分才出），与 TvPickerDialog 同形态。
    if (ratingPickerOpen && match != null) {
        val options = buildList {
            addAll((1..10).map { "$it 分" })
            if (panel.rating != null) add("清除评分")
        }
        TvPickerDialog(
            title = "评分",
            subtitle = match.title,
            options = options,
            selected = panel.rating?.let { it - 1 } ?: 0,
            onPick = { index ->
                ratingPickerOpen = false
                if (index < 10) {
                    val value = index + 1
                    toast({ panel.setRating(value) }, "Trakt 评分：$value 分")
                } else {
                    toast({ panel.setRating(null) }, "已清除 Trakt 评分")
                }
            },
            onDismiss = { ratingPickerOpen = false },
        )
    }
}

/**
 * Trakt 弹层里的操作行：标签 + 当前值，玻璃底 + 焦点环（同 TvPickerOption
 * 语言）；OK 触发 [onClick]。
 */
@Composable
private fun TvTraktActionRow(
    label: String,
    value: String,
    focusRequester: FocusRequester,
    onFocusChanged: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    val palette = DvTheme.palette
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(9.dp)
    Row(
        Modifier
            .focusRequester(focusRequester)
            .fillMaxWidth()
            .onFocusChanged {
                focused = it.isFocused
                onFocusChanged(it.isFocused)
            }
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .background(if (focused) palette.glass else palette.surfaceAlt, shape)
            .tvFocusRing(focused, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            color = palette.text,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Text(value, color = palette.faint, fontSize = 13.sp)
    }
}