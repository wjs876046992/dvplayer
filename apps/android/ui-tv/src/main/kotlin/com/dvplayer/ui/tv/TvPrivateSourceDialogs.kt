package com.dvplayer.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dvplayer.core.MediaLibrary
import com.dvplayer.core.SourceConfig
import com.dvplayer.core.SourceConnection
import com.dvplayer.data.DvRepository
import com.dvplayer.data.friendlyError
import com.dvplayer.design.DvTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val TvPrivateWrongPasswordText = "密码错误"
internal const val TvPrivateListTitle = "隐藏服务器"

/** 持久当前源 id 指向非隐私配置才生效，否则回落「全部源」（null）。 */
internal fun tvNormalActiveSourceId(activeId: String, normalConfigs: List<SourceConfig>): String? =
    activeId.takeIf { id -> normalConfigs.any { it.id == id } }

/** 解锁挂载后可进入条件：连接成功，或离线索引可用且该源已有可用库。 */
internal fun tvPrivateUnlockAllowed(conn: SourceConnection?, libraryCount: Int): Boolean =
    conn?.ok == true || (conn?.offlineIndex == true && libraryCount > 0)

/** 隐私库页展示的库：只属于目标源且滤掉 category == "hidden"。 */
internal fun tvPrivateSessionLibraries(libs: List<MediaLibrary>, sourceId: String): List<MediaLibrary> =
    libs.filter { it.sourceId == sourceId && it.category != "hidden" }

/** 隐藏入口弹窗链状态：同一时刻只组合其中一层。 */
internal sealed interface TvPrivateFlow {
    data object None : TvPrivateFlow
    data class SourceList(val focusId: String? = null, val error: String? = null) : TvPrivateFlow
    data class Password(val sourceId: String) : TvPrivateFlow
    data class VerifyForManage(val sourceId: String) : TvPrivateFlow
    data class Manage(val sourceId: String) : TvPrivateFlow
    data class Unlocking(val sourceId: String) : TvPrivateFlow
}

/**
 * 隐藏服务器入口的弹窗链：列表 →（密码框 / 管理验证 / 管理面板 / 解锁挂载）。
 * 关闭上层子框回列表时按 sourceId 恢复行焦点；密码校验与增量挂载都在协程里执行并防重入。
 */
@Composable
internal fun TvPrivateSourceDialogs(
    repo: DvRepository,
    flow: TvPrivateFlow,
    onFlowChange: (TvPrivateFlow) -> Unit,
    onOpenSource: (SourceConfig) -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val hidden = repo.liveHiddenConfigs

    // 取消隐藏最后一台隐藏源（或记录被外部移除）时自动关闭空列表。
    LaunchedEffect(hidden.size, flow) {
        if (hidden.isEmpty() &&
            (flow is TvPrivateFlow.SourceList || flow is TvPrivateFlow.Unlocking)
        ) {
            onClose()
        }
    }

    fun startUnlock(cfg: SourceConfig) {
        if (flow is TvPrivateFlow.Unlocking) return
        onFlowChange(TvPrivateFlow.Unlocking(cfg.id))
        scope.launch {
            val conn = try {
                repo.unlockPrivateSource(cfg)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val libCount = repo.libraryOf(cfg.id).size
            if (tvPrivateUnlockAllowed(conn, libCount)) {
                onOpenSource(cfg)
            } else {
                onFlowChange(
                    TvPrivateFlow.SourceList(
                        focusId = cfg.id,
                        error = "连接失败：" + friendlyError(conn?.error),
                    ),
                )
            }
        }
    }

    fun selectSource(cfg: SourceConfig) {
        if (flow is TvPrivateFlow.Unlocking) return
        val record = runCatching { repo.latestPrivacyRecord(cfg.id) }.getOrNull()
        if (record == null) {
            // 记录刚被删除或读取异常：刷新快照留在列表，绝不按免密放行孤儿项。
            repo.reloadPrivacyRecords()
            return
        }
        if (record.canEnterWithoutPassword) {
            startUnlock(cfg)
        } else {
            onFlowChange(TvPrivateFlow.Password(cfg.id))
        }
    }

    when (val current = flow) {
        TvPrivateFlow.None -> Unit
        is TvPrivateFlow.SourceList, is TvPrivateFlow.Unlocking -> {
            val listState = current as? TvPrivateFlow.SourceList
            val unlockingId = (current as? TvPrivateFlow.Unlocking)?.sourceId
            TvPrivateSourceListDialog(
                hidden = hidden,
                passwordSourceIds = repo.privacyRecords.filterValues { !it.canEnterWithoutPassword }.keys,
                unlockingId = unlockingId,
                errorText = listState?.error,
                initialFocusId = listState?.focusId ?: hidden.firstOrNull()?.id,
                onSelect = { cfg -> selectSource(cfg) },
                onManage = { cfg ->
                    if (unlockingId == null) {
                        val record = runCatching { repo.latestPrivacyRecord(cfg.id) }.getOrNull()
                        if (record != null && !record.canEnterWithoutPassword) {
                            onFlowChange(TvPrivateFlow.VerifyForManage(cfg.id))
                        } else if (record != null) {
                            onFlowChange(TvPrivateFlow.Manage(cfg.id))
                        } else {
                            repo.reloadPrivacyRecords()
                        }
                    }
                },
                onDismiss = onClose,
            )
        }
        is TvPrivateFlow.Password -> {
            val sourceId = current.sourceId
            TvPrivatePasswordDialog(
                title = "输入隐私密码",
                onVerify = { pw -> repo.verifyPrivatePassword(sourceId, pw) },
                onVerified = {
                    val cfg = repo.configs.firstOrNull { it.id == sourceId }
                    if (cfg != null) startUnlock(cfg)
                },
                onDismiss = { onFlowChange(TvPrivateFlow.SourceList(focusId = sourceId)) },
            )
        }
        is TvPrivateFlow.VerifyForManage -> {
            val sourceId = current.sourceId
            TvPrivatePasswordDialog(
                title = "验证当前隐私密码",
                onVerify = { pw -> repo.verifyPrivatePassword(sourceId, pw) },
                onVerified = { onFlowChange(TvPrivateFlow.Manage(sourceId)) },
                onDismiss = { onFlowChange(TvPrivateFlow.SourceList(focusId = sourceId)) },
            )
        }
        is TvPrivateFlow.Manage -> {
            val sourceId = current.sourceId
            val cfg = repo.configs.firstOrNull { it.id == sourceId }
            if (cfg == null) {
                LaunchedEffect(sourceId) {
                    onFlowChange(TvPrivateFlow.SourceList(focusId = null))
                }
            } else {
                TvPrivateManageDialog(
                    repo = repo,
                    cfg = cfg,
                    onBack = { onFlowChange(TvPrivateFlow.SourceList(focusId = sourceId)) },
                    onUnhidden = { onFlowChange(TvPrivateFlow.SourceList(focusId = sourceId)) },
                )
            }
        }
    }
}

/** 隐藏服务器列表：每行进入按钮 + 右侧「管理」按钮，行 FocusRequester 按 sourceId 键控。 */
@Composable
internal fun TvPrivateSourceListDialog(
    hidden: List<SourceConfig>,
    passwordSourceIds: Set<String>,
    unlockingId: String?,
    errorText: String?,
    initialFocusId: String?,
    onSelect: (SourceConfig) -> Unit,
    onManage: (SourceConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = DvTheme.palette
    val busy = unlockingId != null
    BackHandler(enabled = !busy) { onDismiss() }

    val rowFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    var focusedSourceId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(initialFocusId, hidden.map { it.id }) {
        val target = initialFocusId ?: hidden.firstOrNull()?.id ?: return@LaunchedEffect
        repeat(8) {
            if (focusedSourceId == target) return@LaunchedEffect
            runCatching { rowFocusRequesters[target]?.requestFocus() }
            delay(24)
        }
    }

    DialogShell {
        Column(
            Modifier
                .widthIn(min = 380.dp, max = 560.dp)
                .heightIn(max = 600.dp),
        ) {
            Text(TvPrivateListTitle, color = palette.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                hidden.forEach { cfg ->
                    val unlockingRow = unlockingId == cfg.id
                    TvPrivateSourceRow(
                        name = cfg.name,
                        badge = if (unlockingRow) "连接中…" else if (cfg.id in passwordSourceIds) "有密码" else "免密",
                        enabled = !busy,
                        focusRequester = rowFocusRequesters.getOrPut(cfg.id) { FocusRequester() },
                        onFocusChange = { isFocused -> if (isFocused) focusedSourceId = cfg.id },
                        onClick = { onSelect(cfg) },
                        onManage = { onManage(cfg) },
                    )
                }
            }
            if (errorText != null) {
                Spacer(Modifier.height(8.dp))
                Text(errorText, color = palette.danger, fontSize = 12.5.sp)
            }
            Spacer(Modifier.height(12.dp))
            TvDialogButton("关闭", enabled = !busy, onClick = onDismiss)
        }
    }
}

@Composable
private fun TvPrivateSourceRow(
    name: String,
    badge: String,
    enabled: Boolean,
    focusRequester: FocusRequester,
    onFocusChange: (Boolean) -> Unit,
    onClick: () -> Unit,
    onManage: () -> Unit,
) {
    val palette = DvTheme.palette
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier
                .weight(1f)
                .focusRequester(focusRequester)
                .then(
                    if (enabled) {
                        Modifier
                            .focusable()
                            .onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyDown &&
                                    (event.key == Key.DirectionCenter || event.key == Key.Enter)
                                ) {
                                    onClick()
                                    true
                                } else {
                                    false
                                }
                            }
                    } else {
                        Modifier
                    },
                )
                .onFocusChanged {
                    focused = it.isFocused
                    onFocusChange(it.isFocused)
                }
                .clickable(enabled = enabled, onClick = onClick)
                .background(if (focused) palette.glassPill else palette.glass, shape)
                .tvFocusRing(focused && enabled, shape)
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                name,
                color = palette.text,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(badge, color = palette.faint, fontSize = 12.sp)
        }
        TvDialogButton(text = "管理", enabled = enabled, onClick = onManage)
    }
}

/**
 * 隐私密码弹窗：自建 DialogShell 以支持内联报错且提交后留在原弹窗。
 * 键盘模式复用设置页偏好：系统键盘档用 [TvImeInput]（secret = true），屏幕键盘档用
 * 脱敏回显 + 眼睛切换 + [TvKeyboard]（symbols = true, chinese = false）。
 */
@Composable
internal fun TvPrivatePasswordDialog(
    title: String,
    onVerify: suspend (String) -> Boolean,
    onVerified: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = DvTheme.palette
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf("") }
    var revealed by remember { mutableStateOf(false) }
    var verifying by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    val useIme = tvUseSystemKeyboard(LocalTvKeyboardMode.current, tvHasUsableIme(context))
    TvImeFallbackNotice()

    BackHandler(enabled = !verifying) { onDismiss() }

    fun submit() {
        if (verifying) return
        verifying = true
        errorText = null
        val submitted = draft
        scope.launch {
            try {
                val ok = onVerify(submitted)
                if (ok) {
                    onVerified()
                } else {
                    verifying = false
                    errorText = TvPrivateWrongPasswordText
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                verifying = false
                errorText = TvPrivateWrongPasswordText
            }
        }
    }

    DialogShell {
        Column(Modifier.widthIn(max = 800.dp)) {
            Text(title, color = palette.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(12.dp))
            if (useIme) {
                TvImeInput(
                    value = draft,
                    onValueChange = { draft = it.take(256); errorText = null },
                    onDone = { submit() },
                    secret = true,
                    doneLabel = if (verifying) "校验中…" else "完成",
                )
            } else {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(palette.surfaceAlt, RoundedCornerShape(10.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = when {
                                draft.isEmpty() -> "输入隐私密码"
                                else -> tvSecretEcho(draft, revealed)
                            },
                            color = if (draft.isEmpty()) palette.faint else palette.text,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (draft.isNotEmpty()) {
                            Spacer(Modifier.width(8.dp))
                            TvSecretEyeToggle(
                                revealed = revealed,
                                onToggle = { revealed = !revealed },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                TvKeyboard(
                    onType = { key -> if (draft.length < 256) { draft += key; errorText = null } },
                    onBackspace = { draft = draft.dropLast(1) },
                    onClear = { draft = "" },
                    onSearch = { submit() },
                    symbols = true,
                    chinese = false,
                    confirmLabel = if (verifying) "校验中…" else "完成",
                )
            }
            if (errorText != null) {
                Spacer(Modifier.height(10.dp))
                Text(errorText!!, color = palette.danger, fontSize = 13.sp)
            }
        }
    }
}

/** 隐藏源管理面板：改新密码（非空才可提交）、清除隐私密码（确认框默认聚焦取消）、取消隐藏。 */
@Composable
internal fun TvPrivateManageDialog(
    repo: DvRepository,
    cfg: SourceConfig,
    onBack: () -> Unit,
    onUnhidden: () -> Unit,
) {
    val palette = DvTheme.palette
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val useIme = tvUseSystemKeyboard(LocalTvKeyboardMode.current, tvHasUsableIme(context))
    TvImeFallbackNotice()

    val passwordRequired = repo.privacyRecords[cfg.id]?.canEnterWithoutPassword != true
    var draft by remember { mutableStateOf("") }
    var revealed by remember { mutableStateOf(false) }
    var editingPassword by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var infoText by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = !busy) {
        if (editingPassword) editingPassword = false else onBack()
    }

    if (editingPassword) {
        DialogShell {
            Column(Modifier.widthIn(max = 800.dp)) {
                Text("输入新隐私密码", color = palette.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text("留空不会修改原密码；完成后点「保存新密码」生效", color = palette.faint, fontSize = 12.sp)
                Spacer(Modifier.height(12.dp))
                if (useIme) {
                    TvImeInput(
                        value = draft,
                        onValueChange = { draft = it.take(256) },
                        onDone = { editingPassword = false },
                        secret = true,
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = when {
                                draft.isEmpty() -> "输入新隐私密码"
                                else -> tvSecretEcho(draft, revealed)
                            },
                            color = if (draft.isEmpty()) palette.faint else palette.text,
                            fontSize = 15.sp,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        if (draft.isNotEmpty()) {
                            Spacer(Modifier.width(8.dp))
                            TvSecretEyeToggle(revealed = revealed, onToggle = { revealed = !revealed })
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    TvKeyboard(
                        onType = { key -> if (draft.length < 256) draft += key },
                        onBackspace = { draft = draft.dropLast(1) },
                        onClear = { draft = "" },
                        onSearch = { editingPassword = false },
                        symbols = true,
                        chinese = false,
                        confirmLabel = "完成",
                    )
                }
                Spacer(Modifier.height(10.dp))
                TvDialogButton("完成", onClick = { editingPassword = false })
            }
        }
    } else {
        DialogShell {
            Column(Modifier.widthIn(min = 360.dp, max = 520.dp)) {
                Text("隐私管理 · ${cfg.name}", color = palette.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(
                    if (passwordRequired) "已设置隐私密码" else "无隐私密码",
                    color = palette.muted,
                    fontSize = 13.sp,
                )
                Spacer(Modifier.height(12.dp))
                TvDialogButton(
                    text = if (draft.isEmpty()) "输入新隐私密码" else "新密码：${tvSecretEcho(draft, revealed, maxDots = 16)}",
                    enabled = !busy,
                    onClick = { editingPassword = true },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (draft.isNotEmpty()) {
                    Text(
                        "已输入 ${draft.length} 位新密码（点上方按钮可修改）",
                        color = palette.faint,
                        fontSize = 11.5.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (infoText != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(infoText!!, color = palette.accentInk, fontSize = 12.sp)
                }
                if (errorText != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(errorText!!, color = palette.danger, fontSize = 12.5.sp)
                }
                Spacer(Modifier.height(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvDialogButton(
                        text = if (busy) "处理中…" else "保存新密码",
                        enabled = draft.isNotEmpty() && !busy,
                        onClick = {
                            if (draft.isEmpty() || busy) return@TvDialogButton
                            busy = true
                            errorText = null
                            infoText = null
                            val newPw = draft
                            scope.launch {
                                val ok = try {
                                    repo.updatePrivatePassword(cfg.id, newPw)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    false
                                }
                                busy = false
                                if (ok) {
                                    draft = ""
                                    infoText = "隐私密码已更新"
                                } else {
                                    errorText = "保存失败，请重试"
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TvDialogButton(
                        text = "清除隐私密码",
                        enabled = !busy,
                        onClick = { confirmClear = true },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TvDialogButton(
                        text = "取消隐藏",
                        enabled = !busy,
                        onClick = {
                            if (busy) return@TvDialogButton
                            busy = true
                            errorText = null
                            scope.launch {
                                val ok = try {
                                    repo.unhidePrivateSource(cfg.id)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    false
                                }
                                busy = false
                                if (ok) {
                                    onUnhidden()
                                } else {
                                    errorText = "取消隐藏失败，请重试"
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TvDialogButton(
                        text = "返回",
                        enabled = !busy,
                        onClick = onBack,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }

    if (confirmClear) {
        TvConfirmDialog(
            title = "清除隐私密码？",
            message = "清除后该服务器仍保持隐藏，但下次选中无需输入密码即可直接进入。",
            confirmText = "清除隐私密码",
            onConfirm = {
                confirmClear = false
                if (busy) return@TvConfirmDialog
                busy = true
                scope.launch {
                    val ok = try {
                        repo.clearPrivatePassword(cfg.id)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                    busy = false
                    if (ok) {
                        draft = ""
                        infoText = "已清除隐私密码，下次选中免密直进"
                        errorText = null
                    } else {
                        errorText = "清除失败，请重试"
                    }
                }
            },
            onDismiss = { confirmClear = false },
        )
    }
}

/**
 * 单源隐私会话覆盖层（只活在内存，不碰持久当前源指针）：
 * 普通服务器源展示该源库列表，库内网格用本地普通 remember 状态渲染 [TvHubLibrary]，
 * 内层 BackHandler 晚于外层声明，BACK 先关网格、再关整个隐私会话；
 * 网盘源渲染 [TvCloudHost]（scoped catalog 只放行本云源），其内部 BackHandler 优先 pop 子目录。
 */
@Composable
internal fun TvPrivateSessionOverlay(
    repo: DvRepository,
    sourceId: String,
    onClose: () -> Unit,
    onOpenDetail: (String) -> Unit,
) {
    val palette = DvTheme.palette
    val cfg = repo.configs.firstOrNull { it.id == sourceId }
    if (cfg != null && TvSourceKinds.isCloud(cfg.kind)) {
        Box(Modifier.fillMaxSize().background(palette.background)) {
            BackHandler(enabled = true) { onClose() }
            TvCloudHost(
                repo = repo,
                sourceId = sourceId,
                onClose = onClose,
                onOpenDetail = onOpenDetail,
                scopedCatalogSourceId = sourceId,
            )
        }
        return
    }

    var privateGridLibraryId by remember(sourceId) { mutableStateOf<String?>(null) }
    var privateGridLibraryTitle by remember(sourceId) { mutableStateOf("") }
    val firstLibFocus = remember(sourceId) { FocusRequester() }
    val libs = tvPrivateSessionLibraries(repo.libraryOf(sourceId), sourceId)

    Box(
        Modifier
            .fillMaxSize()
            .background(palette.background)
            .padding(horizontal = TvSafeEdge, vertical = TvSafeEdge),
    ) {
        BackHandler(enabled = true) { onClose() }
        val gridId = privateGridLibraryId
        if (gridId != null) {
            BackHandler(enabled = true) {
                privateGridLibraryId = null
                privateGridLibraryTitle = ""
            }
            TvHubLibrary(
                repo = repo,
                libraryId = gridId,
                initialTitle = privateGridLibraryTitle,
                onOpenDetail = onOpenDetail,
                onBack = {
                    privateGridLibraryId = null
                    privateGridLibraryTitle = ""
                },
            )
        } else {
            LaunchedEffect(sourceId, libs.map { it.id }) {
                if (libs.isNotEmpty()) runCatching { firstLibFocus.requestFocus() }
            }
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "媒体库",
                        color = palette.text,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    TvDialogButton("关闭", onClick = onClose)
                }
                Spacer(Modifier.height(16.dp))
                if (libs.isEmpty()) {
                    Text("该服务器暂无可浏览的媒体库", color = palette.faint, fontSize = 14.sp)
                } else {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        libs.forEachIndexed { index, lib ->
                            var focused by remember { mutableStateOf(false) }
                            val shape = RoundedCornerShape(12.dp)
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .then(if (index == 0) Modifier.focusRequester(firstLibFocus) else Modifier)
                                    .focusable()
                                    .onPreviewKeyEvent { event ->
                                        if (event.type == KeyEventType.KeyDown &&
                                            (event.key == Key.DirectionCenter || event.key == Key.Enter)
                                        ) {
                                            privateGridLibraryId = lib.id
                                            privateGridLibraryTitle = lib.title
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                    .onFocusChanged { focused = it.isFocused }
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ) {
                                        privateGridLibraryId = lib.id
                                        privateGridLibraryTitle = lib.title
                                    }
                                    .background(if (focused) palette.glassPill else palette.surface, shape)
                                    .tvFocusRing(focused, shape)
                                    .testTag("tvPrivateLib_${lib.id}")
                                    .padding(horizontal = 18.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    lib.title,
                                    color = palette.text,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f),
                                )
                                lib.itemCount?.let { count ->
                                    Text("$count 项", color = palette.faint, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
