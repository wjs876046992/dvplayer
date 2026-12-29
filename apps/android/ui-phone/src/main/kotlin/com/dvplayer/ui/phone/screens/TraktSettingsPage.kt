package com.dvplayer.ui.phone.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dvplayer.data.trakt.TraktClient
import com.dvplayer.data.trakt.TraktDeviceCode
import com.dvplayer.data.trakt.TraktError
import com.dvplayer.design.DvGlyph
import com.dvplayer.design.DvSpace
import com.dvplayer.design.DvTheme
import com.dvplayer.design.DvToasts
import com.dvplayer.design.DvType
import com.dvplayer.ui.phone.ui.SoftButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 「Trakt」子页面：设备码登录、账号状态、断开、应用凭据。
 *
 * 设备码流程不需要密码，也不开浏览器回调：点「连接」后显示 8 位码，
 * 用户在 trakt.tv/activate 上确认，这边按 interval 轮询到 token 就完成
 * （与 macOS `TraktSettingsCard` 同一流程同一文案口径）。
 */
@Composable
internal fun SettingsTraktPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val client = remember { TraktClient.shared(context) }
    val p = DvTheme.palette
    val scope = rememberCoroutineScope()

    var loggedIn by remember { mutableStateOf(client.isLoggedIn()) }
    var username by remember { mutableStateOf(client.currentUsername()) }
    var device by remember { mutableStateOf<TraktDeviceCode?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    // 有没有生效凭据（构建没带、设置里也没填）：下面「无凭据输入框」的渲染
    // 条件与「连接 Trakt」按钮的禁用判断共用这一处，避免两处口径漂移。
    // 与桌面端同语义：没有凭据时按钮禁用（macOS .disabled(!isConfigured)、
    // Windows IsEnabled = IsConfigured），点了也不发起设备码流程。
    val credentialsMissing = client.credentials() == null

    // 登录后补一次用户名（设备码响应里没有）；失败不算错，状态行显示「已连接」即可。
    LaunchedEffect(loggedIn) {
        if (loggedIn) {
            client.rememberUsername()
            username = client.currentUsername()
        }
    }

    // 轮询：有设备码期间每 interval 秒问一次；用户在网页上确认后 token 落盘、
    // 切到已连接。过期 / 被拒 / 其它错误都停下面板、状态行给一句人话。
    LaunchedEffect(device) {
        val code = device ?: return@LaunchedEffect
        var waited = 0.0
        while (waited < code.expiresIn) {
            delay(code.interval * 1000)
            waited += code.interval
            try {
                client.pollDeviceToken(code)
                client.rememberUsername()
                device = null
                username = client.currentUsername()
                loggedIn = true
                status = "已连接"
                return@LaunchedEffect
            } catch (e: TraktError.DevicePending) {
                continue
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                device = null
                status = e.message ?: "连接失败"
                return@LaunchedEffect
            }
        }
        device = null
        status = "设备码过期了，重新连接一次"
    }

    fun openVerification(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            DvToasts.show("这台设备打不开网页，手动访问 trakt.tv/activate")
        }
    }

    fun startLogin() {
        // 无凭据时按钮已禁用；这里再挡一道，点了也不会发起设备码流程
        // （SoftButton 的 active 只控视觉，点击回调仍会进来）。
        if (busy || credentialsMissing) return
        busy = true
        status = null
        scope.launch {
            try {
                val code = client.startDeviceLogin()
                device = code
                status = "等待在网页上确认…"
                // 与 macOS 同：发起后直接打开激活页，用户输码即可。
                openVerification(code.verificationUrl)
            } catch (e: Exception) {
                status = e.message ?: "连接失败"
            } finally {
                busy = false
            }
        }
    }

    fun cancelLogin() {
        device = null
        status = null
    }

    fun logOut() {
        if (busy) return
        busy = true
        scope.launch {
            client.logOut()
            loggedIn = false
            username = null
            device = null
            status = "已断开 Trakt"
            busy = false
        }
    }

    SettingsSubPage(title = "Trakt", onBack = onBack) {
        item {
            GroupTitle("Trakt（观看记录）")
            Spacer(Modifier.height(8.dp))
            CardBox {
                Column(Modifier.padding(DvSpace.CardPad)) {
                    Text(
                        "连接自己的 Trakt 账号：播放时自动上报进度，详情页可以评分、"
                            + "加入收藏 / 待看。数据只写到你的 Trakt 里，不经过我们的服务器。",
                        style = DvType.Micro,
                        color = p.faint,
                    )

                    // 没有生效凭据（构建没带、设置里也没填）才出输入框；
                    // 与 macOS 同：内置了就整段不显示。
                    if (credentialsMissing) {
                        Spacer(Modifier.height(DvSpace.RowGap))
                        Text(
                            "这个构建没有内置 Trakt 应用凭据。去 Trakt 网站建一个 API 应用"
                                + "（Redirect URI 填 urn:ietf:wg:oauth:2.0:oob），"
                                + "把 Client ID / Secret 填在这里。",
                            style = DvType.Micro,
                            color = p.faint,
                        )
                        var clientId by remember(client.prefs.clientIdOverride) {
                            mutableStateOf(client.prefs.clientIdOverride)
                        }
                        var clientSecret by remember { mutableStateOf("") }
                        SettingsField("Client ID", clientId) { clientId = it }
                        SettingsField("Client Secret", clientSecret, isSecret = true) {
                            clientSecret = it
                        }
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SoftButton(
                                text = "保存",
                                glyph = DvGlyph.Check,
                                onClick = {
                                    val ok = client.prefs.saveCredentials(clientId, clientSecret)
                                    DvToasts.show(
                                        if (ok) "已保存" else "保存失败，请检查系统安全存储",
                                    )
                                },
                            )
                            Text(
                                "打开 Trakt 应用管理页",
                                style = DvType.Micro,
                                color = p.accentInk,
                                modifier = Modifier
                                    .align(Alignment.CenterVertically)
                                    .clickable {
                                        openVerification("https://app.trakt.tv/settings/apps/api")
                                    },
                            )
                        }
                    }

                    Spacer(Modifier.height(DvSpace.RowGap))

                    if (loggedIn) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            DvGlyph(
                                DvGlyph.CheckCircle,
                                tint = p.success,
                                sizeDp = 18,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                username?.let { "已连接：$it" } ?: "已连接 Trakt",
                                style = DvType.Body,
                                color = p.text,
                                modifier = Modifier.weight(1f),
                            )
                            SoftButton(
                                text = "断开",
                                glyph = DvGlyph.EyeOff,
                                onClick = { logOut() },
                            )
                        }
                    } else {
                        val code = device
                        if (code != null) {
                            Text(
                                "在浏览器里打开 ${code.verificationUrl}，输入下面的码：",
                                style = DvType.Micro,
                                color = p.faint,
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    code.userCode,
                                    style = DvType.CardTitle.copy(
                                        fontFamily = FontFamily.Monospace,
                                        // 与桌面 TraktSettingsCard 同口径：20pt semibold 等宽。
                                        fontSize = 20.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = p.accent,
                                    modifier = Modifier.weight(1f),
                                )
                                SoftButton(
                                    text = "打开网页",
                                    glyph = DvGlyph.Link,
                                    onClick = { openVerification(code.verificationUrl) },
                                )
                                Spacer(Modifier.width(8.dp))
                                SoftButton(
                                    text = "取消",
                                    glyph = DvGlyph.Back,
                                    onClick = { cancelLogin() },
                                )
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SoftButton(
                                    text = "连接 Trakt",
                                    glyph = DvGlyph.Trakt,
                                    // 与桌面端同：无凭据时按钮置灰禁用（startLogin 里
                                    // 还有一道同口径守卫，点击也不会发设备码请求）。
                                    active = !busy && !credentialsMissing,
                                    onClick = { startLogin() },
                                )
                            }
                        }
                    }

                    status?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, style = DvType.Micro, color = p.faint)
                    }
                }
            }
        }

        // 播放时自动同步开关（与 macOS TraktSettingsCard 同文案同语义）：
        // 只有登录后才有意义，没连接时不出这行。改动落盘即生效——
        // 播放会话在创建时读快照，播放中改动不热切换（同桌面端）。
        if (loggedIn) {
            item {
                CardBox {
                    SettingRow(
                        DvGlyph.Trakt,
                        "播放时自动同步观看进度",
                        null,
                        subtitle = "播放媒体库内容时向 Trakt 上报开始 / 暂停 / 结束；" +
                            "直播与本地文件不上报",
                        tone = SettingTone.Green,
                    ) {
                        DvToggle(client.prefs.scrobbleEnabled) {
                            client.prefs.chooseScrobbleEnabled(it)
                        }
                    }
                }
            }
        }
    }
}