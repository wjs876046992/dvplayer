package com.dvplayer.ui.phone.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dvplayer.data.trakt.TraktPanelState
import com.dvplayer.design.DvRadius
import com.dvplayer.design.DvTheme
import com.dvplayer.design.DvToasts
import com.dvplayer.design.DvType
import com.dvplayer.design.clickableNoRipple
import kotlinx.coroutines.launch

/**
 * 详情页 Trakt 底部弹层：评分 / 待看 / 收藏（与 macOS `TraktPanel` 同一份语义）。
 *
 * 只对整部片 / 整部剧操作，匹配与三态的加载、写入都在 [TraktPanelState]：
 * - 未登录：一句「去设置 → Trakt 连接」的提示；
 * - 正在匹配：小转圈；
 * - 没匹配到：「Trakt 上没有找到「X」，不挂载」，不出操作区；
 * - 匹配到：匹配标题 + 评分 1–10（再点已选中的 = 清除）+ 待看 / 收藏开关。
 *
 * 形态照 [PickerSheet]（Material3 ModalBottomSheet + 把手 + 主题色），
 * 写操作成功 / 失败的 toast 文案与 macOS 逐条对齐。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TraktPanelSheet(
    panel: TraktPanelState,
    /** 用于「没找到」提示的片名（已清洗）。 */
    title: String,
    onDismiss: () -> Unit,
) {
    val p = DvTheme.palette
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun toast(work: suspend () -> Unit, success: String) {
        scope.launch {
            runCatching { work() }
                .onSuccess { DvToasts.show(success) }
                .onFailure { DvToasts.show("Trakt：${it.message}") }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = p.surface,
        contentColor = p.text,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 4.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(DvRadius.Capsule))
                    .background(p.divider),
            )
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Trakt", style = DvType.SectionTitle, color = p.text)
                Spacer(Modifier.weight(1f))
                panel.match?.webUrl?.let { url ->
                    Text(
                        "在 Trakt 打开",
                        style = DvType.Micro,
                        color = p.accentInk,
                        modifier = Modifier.clickableNoRipple {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(url)),
                                )
                            }.onFailure {
                                DvToasts.show("这台设备打不开网页，手动访问 trakt.tv")
                            }
                        },
                    )
                }
            }
            Spacer(Modifier.size(12.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(
                        if (p.isDark) Color.White.copy(alpha = 0.08f)
                        else Color.Black.copy(alpha = 0.09f),
                    ),
            )
            Spacer(Modifier.size(12.dp))

            val match = panel.match
            when {
                panel.loading -> {
                    Text("正在匹配…", style = DvType.Micro, color = p.faint)
                }

                panel.error != null -> {
                    Text(panel.error!!, style = DvType.Micro, color = p.faint)
                }

                match == null -> {
                    Text(
                        "Trakt 上没有找到「$title」，不挂载。",
                        style = DvType.Micro,
                        color = p.faint,
                    )
                }

                else -> {
                    Text(
                        match.title + (match.year?.let { "（$it）" } ?: ""),
                        style = DvType.Micro,
                        color = p.faint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.size(14.dp))

                    // 评分：1–10 小圆片，点已选中的 = 清除（与 macOS 菜单「清除评分」同语义）。
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("评分", style = DvType.Body, color = p.text)
                        Spacer(Modifier.weight(1f))
                        Text(
                            panel.rating?.let { "$it / 10" } ?: "未评分",
                            style = DvType.Micro,
                            color = p.faint,
                        )
                    }
                    Spacer(Modifier.size(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        (1..10).forEach { value ->
                            TraktRatingChip(
                                value = value,
                                selected = panel.rating == value,
                                enabled = !panel.busy,
                                onClick = {
                                    if (panel.rating == value) {
                                        toast({ panel.setRating(null) }, "已清除 Trakt 评分")
                                    } else {
                                        toast({ panel.setRating(value) }, "Trakt 评分：$value 分")
                                    }
                                },
                            )
                        }
                    }
                    Spacer(Modifier.size(16.dp))

                    TraktToggleRow(
                        label = "加入待看",
                        on = panel.inWatchlist,
                        onToggle = { on ->
                            if (!panel.busy) {
                                toast(
                                    { panel.setWatchlist(on) },
                                    if (on) "已加入 Trakt 待看" else "已从 Trakt 待看移除",
                                )
                            }
                        },
                    )
                    Spacer(Modifier.size(4.dp))
                    TraktToggleRow(
                        label = "加入收藏",
                        on = panel.inCollection,
                        onToggle = { on ->
                            if (!panel.busy) {
                                toast(
                                    { panel.setCollection(on) },
                                    if (on) "已加入 Trakt 收藏" else "已从 Trakt 收藏移除",
                                )
                            }
                        },
                    )
                }
            }
        }
    }
}

/** 评分小圆片：选中 = 主色底白字；禁用（有写在飞）半透明。 */
@Composable
private fun TraktRatingChip(
    value: Int,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val p = DvTheme.palette
    Box(
        Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(percent = 50))
            .background(
                when {
                    selected -> p.accent
                    else -> if (p.isDark) Color.White.copy(alpha = 0.10f)
                    else Color.Black.copy(alpha = 0.07f)
                },
            )
            .then(if (enabled) Modifier.clickableNoRipple(onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "$value",
            style = DvType.Micro,
            color = if (selected) Color.White else p.text.copy(alpha = if (enabled) 1f else 0.4f),
        )
    }
}

/** 待看 / 收藏开关行：标签 + [DvToggle]（与设置页开关行同一控件）。 */
@Composable
private fun TraktToggleRow(
    label: String,
    on: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val p = DvTheme.palette
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = DvType.Body, color = p.text)
        Spacer(Modifier.weight(1f))
        DvToggle(on, onToggle)
    }
}