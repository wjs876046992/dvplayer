package com.dvplayer.ui.phone.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dvplayer.data.download.DownloadStatus
import com.dvplayer.data.download.DownloadTask
import com.dvplayer.data.download.MediaDownloadManager
import com.dvplayer.data.download.MediaDownloadPolicy
import com.dvplayer.design.DvRadius
import com.dvplayer.design.DvTheme
import com.dvplayer.design.DvType
import com.dvplayer.design.clickableNoRipple

/**
 * 下载管理弹层：进行中的任务（进度 / 速度 / 取消）、失败重试、已完成删除、
 * 一键清除已结束。任务状态来自 [MediaDownloadManager]（Compose snapshot，
 * 下载推进自动重组），这里只消费不持有。
 *
 * 最小形态：一个列表 + 行内动作，不做分组 / 排序 / 筛选。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsSheet(
    onDismiss: () -> Unit,
) {
    val p = DvTheme.palette
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // 观察管理器状态：读 / 排序都落在 snapshot 列表上，任务一变这里就重组。
    val tasks = MediaDownloadManager.tasks
    // 新任务在上：按更新时间倒序（完成 / 失败的行也会因状态更新浮上来）。
    val ordered = tasks.sortedByDescending { it.updatedAt }
    val hasFinished = tasks.any { !it.isActive }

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
                Column(Modifier.weight(1f)) {
                    Text("下载", style = DvType.SectionTitle, color = p.text)
                    Text(
                        "下载完成后自动入库，可在「下载」源里播放",
                        style = DvType.Micro,
                        color = p.faint,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
                if (hasFinished) {
                    Text(
                        "清除已结束",
                        style = DvType.Micro,
                        color = p.muted,
                        modifier = Modifier
                            .clip(RoundedCornerShape(DvRadius.Control))
                            .clickableNoRipple { MediaDownloadManager.clearFinished() }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(
                        if (p.isDark) Color.White.copy(alpha = 0.08f)
                        else Color.Black.copy(alpha = 0.09f),
                    ),
            )
            Spacer(Modifier.height(4.dp))

            if (ordered.isEmpty()) {
                Text(
                    "暂无下载任务",
                    style = DvType.Body,
                    color = p.faint,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    textAlign = TextAlign.Center,
                )
            } else {
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(ordered, key = { it.itemId }) { task ->
                        DownloadTaskRow(task)
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadTaskRow(task: DownloadTask) {
    val p = DvTheme.palette
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                task.title,
                style = DvType.CardTitle,
                color = p.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            when (task.status) {
                DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> TextButton("取消") {
                    MediaDownloadManager.cancel(task.itemId)
                }
                DownloadStatus.FAILED, DownloadStatus.CANCELED -> TextButton("重试") {
                    MediaDownloadManager.retry(task.itemId)
                }
                DownloadStatus.DONE -> TextButton("删除") {
                    MediaDownloadManager.deleteCompleted(task.itemId)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        // 进度条：下载中给确定进度（总大小未知走不确定）；排队中给空条。
        if (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.QUEUED) {
            val percent = task.percent
            if (percent == null && task.status == DownloadStatus.DOWNLOADING) {
                LinearProgressIndicator(
                    color = p.accent,
                    trackColor = p.divider,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(DvRadius.Capsule)),
                )
            } else {
                LinearProgressIndicator(
                    progress = { (percent ?: 0) / 100f },
                    color = p.accent,
                    trackColor = p.divider,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(DvRadius.Capsule)),
                )
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            statusText(task),
            style = DvType.Micro,
            color = if (task.status == DownloadStatus.FAILED) p.danger else p.faint,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TextButton(label: String, onClick: () -> Unit) {
    val p = DvTheme.palette
    Text(
        label,
        style = DvType.Micro,
        color = p.accent,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(DvRadius.Control))
            .clickableNoRipple(onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/** 任务状态行文案：进度 / 速度 / 大小 / 失败原因。 */
internal fun statusText(task: DownloadTask): String = when (task.status) {
    DownloadStatus.QUEUED -> "排队中…"
    DownloadStatus.DOWNLOADING -> {
        val percent = task.percent
        // 跨模块属性不能 smart cast：先拿到局部变量再判空。
        val total = task.bytesTotal
        val size = if (total != null && total > 0) {
            "${MediaDownloadPolicy.formatBytes(task.bytesDone)} / ${MediaDownloadPolicy.formatBytes(total)}"
        } else {
            MediaDownloadPolicy.formatBytes(task.bytesDone)
        }
        val speed = MediaDownloadPolicy.formatSpeed(task.speedBps)
        buildString {
            if (percent != null) append("$percent% · ")
            append(size)
            if (speed.isNotEmpty()) {
                append(" · ")
                append(speed)
            }
        }
    }
    DownloadStatus.DONE -> {
        val size = task.filePath
            ?.let { runCatching { java.io.File(it).length() }.getOrNull() }
            ?.takeIf { it > 0 }
            ?.let { MediaDownloadPolicy.formatBytes(it) }
        if (size != null) "已完成 · $size" else "已完成 · 已入库"
    }
    DownloadStatus.FAILED -> task.error ?: "下载失败"
    DownloadStatus.CANCELED -> "已取消"
}