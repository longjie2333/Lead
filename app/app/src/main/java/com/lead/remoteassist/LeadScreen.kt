package com.lead.remoteassist

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.extra.SuperArrow
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.extra.SuperDialog
import top.yukonga.miuix.kmp.extra.SuperDropdown
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Copy
import top.yukonga.miuix.kmp.icon.extended.Link
import top.yukonga.miuix.kmp.icon.extended.ScreenMirroring
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.icon.extended.Share
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

// Activity 1.11 uses BackHandler, while Miuix overlays listen for NavigationEvent.
@Composable
private fun MiuixNavigation(content: @Composable () -> Unit) {
    val owner = rememberNavigationEventDispatcherOwner(parent = null)
    val input = remember {
        object : NavigationEventInput() {
            var hasOverlay by mutableStateOf(false)

            override fun onHasEnabledHandlersChanged(hasEnabledHandlers: Boolean) {
                hasOverlay = hasEnabledHandlers
            }

            fun back() = dispatchOnBackCompleted()
        }
    }
    DisposableEffect(owner) {
        owner.navigationEventDispatcher.addInput(input)
        onDispose { owner.navigationEventDispatcher.removeInput(input) }
    }
    BackHandler(enabled = input.hasOverlay) { input.back() }
    CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner, content = content)
}

@Composable
internal fun LeadScreen(
    settings: Boolean,
    onSettingsChange: (Boolean) -> Unit,
    onStart: () -> Unit,
    onShareScreen: () -> Unit,
    accessibilityEnabled: Boolean,
    onOpenAccessibility: () -> Unit,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
    onQualityChange: (String) -> Unit,
    onRelayChange: (Boolean) -> Unit,
    onBlockSelfControlChange: (Boolean) -> Unit,
    onCheckUpdates: () -> Unit,
    onReset: () -> Unit,
) {
    val config = Lead.currentConfig
    val stage = Lead.stage
    val inSettings = settings && config != null
    var showImport by rememberSaveable { mutableStateOf(false) }
    val onImport = { showImport = true }
    var reset by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(stage, Lead.asking) {
        if (stage == Stage.REQUEST || Lead.asking) {
            reset = false
            onSettingsChange(false)
        }
    }
    BackHandler(enabled = inSettings) { onSettingsChange(false) }
    MiuixNavigation {
        MiuixTheme(controller = remember { ThemeController() }) {
            Scaffold(
                topBar = {
                    SmallTopAppBar(
                        title = if (inSettings) "设置" else "Lead",
                        navigationIcon = {
                            if (inSettings) {
                                IconButton(onClick = { onSettingsChange(false) }, modifier = Modifier.size(48.dp)) {
                                    Icon(MiuixIcons.Back, "返回")
                                }
                            }
                        },
                        actions = {
                            if (config != null && !inSettings) {
                                IconButton(onClick = { onSettingsChange(true) }, modifier = Modifier.size(48.dp)) {
                                    Icon(MiuixIcons.Settings, "设置")
                                }
                            }
                        },
                    )
                },
                bottomBar = {
                    if (!inSettings || stage != Stage.IDLE) {
                        SessionAction(stage, config != null, onImport, onStart)
                    }
                },
            ) { padding ->
                BoxWithConstraints(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
                    val content = Modifier.widthIn(max = 520.dp).fillMaxSize().padding(horizontal = 16.dp)
                    if (inSettings) {
                        SettingsPage(
                            content, config, onQualityChange, onRelayChange, onBlockSelfControlChange, onImport,
                            onCheckUpdates = onCheckUpdates, onReset = { reset = true },
                        )
                    } else {
                        val compact = maxHeight < 520.dp || LocalDensity.current.fontScale > 1.3f
                        val gap = if (compact) 16.dp else 36.dp
                        key(stage, Lead.asking) {
                            Column(
                                modifier = content.verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
                            ) {
                                if (!compact) SessionIcon(stage)
                                SessionStatus(config != null, stage)
                                when (stage) {
                                    Stage.IDLE, Stage.WAITING -> if (config != null) {
                                        InvitationCard(onCopy = { onCopy(config.link) }, onShare = { onShare(config.link) })
                                    }
                                    Stage.REQUEST -> DecisionCard("允许共享屏幕", onShareScreen, "拒绝") {
                                        Lead.core?.reject(Lead.id)
                                    }
                                    Stage.SHARING -> ControlCard(accessibilityEnabled, onOpenAccessibility)
                                    else -> Unit
                                }
                            }
                        }
                    }
                }
                ConfigImportDialog(
                    show = showImport,
                    onDismiss = { showImport = false },
                    onImported = { onSettingsChange(false) },
                )
                SuperDialog(
                    show = reset && config != null,
                    title = "重置邀请链接？",
                    summary = if (stage == Stage.IDLE) "旧链接将失效。" else "旧链接将失效，当前协助将结束。",
                    onDismissRequest = { reset = false },
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton("取消", { reset = false }, Modifier.weight(1f))
                        TextButton(
                            text = "重置",
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.textButtonColors(
                                color = MiuixTheme.colorScheme.error,
                                textColor = MiuixTheme.colorScheme.onError,
                            ),
                            onClick = {
                                reset = false
                                onReset()
                            },
                        )
                    }
                }
                SuperDialog(
                    show = Lead.status.isNotEmpty(),
                    title = "Lead",
                    summary = Lead.status,
                    onDismissRequest = { Lead.status = "" },
                ) {
                    TextButton("确定", { Lead.status = "" }, Modifier.fillMaxWidth(), colors = ButtonDefaults.textButtonColorsPrimary())
                }
            }
        }
    }
}

@Composable
private fun SessionAction(stage: Stage, configured: Boolean, onImport: () -> Unit, onStart: () -> Unit) {
    val idle = stage == Stage.IDLE
    val text = when {
        stage == Stage.SHARING -> "停止协助"
        !idle -> "停止等待"
        Lead.importing -> "正在导入配置…"
        configured -> "开始等待"
        else -> "导入配置"
    }
    Box(
        Modifier.fillMaxWidth().windowInsetsPadding(
            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
        ).padding(horizontal = 20.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        TextButton(
            text = text,
            modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(),
            minHeight = 54.dp,
            enabled = !idle || (!Lead.importing && !ConfigStore.resetting),
            colors = if (idle) ButtonDefaults.textButtonColorsPrimary() else ButtonDefaults.textButtonColors(
                color = MiuixTheme.colorScheme.surfaceContainer,
                textColor = MiuixTheme.colorScheme.error,
            ),
            onClick = when {
                !idle -> Lead::stop
                configured -> onStart
                else -> onImport
            },
        )
    }
}

@Composable
private fun SessionIcon(stage: Stage) {
    val colors = MiuixTheme.colorScheme
    val busy = Lead.importing || stage == Stage.CONNECTING || stage == Stage.RETRY || stage == Stage.CONSENT
    Box(Modifier.size(168.dp).background(colors.primary.copy(alpha = 0.05f), CircleShape), Alignment.Center) {
        Box(Modifier.size(136.dp).background(colors.primary.copy(alpha = 0.10f), CircleShape))
        if (busy || stage == Stage.WAITING) CircularProgressIndicator(size = 136.dp, strokeWidth = 3.dp)
        Box(
            Modifier.size(104.dp).background(Brush.verticalGradient(listOf(colors.primaryContainer, colors.primary)), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(MiuixIcons.Light.ScreenMirroring, null, Modifier.size(56.dp), tint = colors.onPrimary)
        }
    }
}

@Composable
private fun SessionStatus(configured: Boolean, stage: Stage) {
    val colors = MiuixTheme.colorScheme
    val protectLead = Lead.currentConfig?.blockSelfControl == true
    val title = when {
        !configured -> "远程协助"
        stage == Stage.IDLE -> "准备就绪"
        Lead.reconnecting -> "等待对方重连"
        stage == Stage.SHARING && Lead.asking -> "对方申请控制"
        stage == Stage.SHARING && Lead.allowed && protectLead -> "对方可控制其他应用"
        stage == Stage.SHARING && Lead.allowed -> "对方可控制屏幕"
        else -> stage.label
    }
    val hint = when {
        !configured -> "导入配置后即可生成邀请链接"
        stage == Stage.IDLE -> "开始等待后，请保持 Lead 在前台"
        stage == Stage.WAITING -> "请保持 Lead 在前台，等待对方打开链接"
        stage == Stage.REQUEST -> "允许后，对方将看到你的整个屏幕"
        Lead.reconnecting -> "15 分钟内未重连将自动结束协助"
        stage == Stage.SHARING && Lead.asking && protectLead -> "允许后，对方可在本次协助中操作其他应用"
        stage == Stage.SHARING && Lead.asking -> "允许后，对方可在本次协助中操作 Lead 和其他应用"
        else -> null
    }
    Column(
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        if (hint != null) Text(hint, fontSize = 15.sp, textAlign = TextAlign.Center, color = colors.onSurfaceVariantSummary)
        if (Lead.transport.isNotEmpty()) Text(Lead.transport, color = colors.primary, fontSize = 14.sp)
    }
}

@Composable
private fun InvitationCard(onCopy: () -> Unit, onShare: () -> Unit) {
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(8.dp)) {
        if (LocalDensity.current.fontScale > 1.3f) {
            LinkAction(MiuixIcons.Copy, "复制链接", onCopy, Modifier.fillMaxWidth())
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            LinkAction(MiuixIcons.Share, "分享链接", onShare, Modifier.fillMaxWidth())
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LinkAction(MiuixIcons.Copy, "复制链接", onCopy, Modifier.weight(1f))
                VerticalDivider(Modifier.height(24.dp))
                LinkAction(MiuixIcons.Share, "分享链接", onShare, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun LinkAction(icon: ImageVector, text: String, onClick: () -> Unit, modifier: Modifier) {
    Button(
        onClick = onClick,
        modifier = modifier,
        colors = ButtonDefaults.buttonColors(color = MiuixTheme.colorScheme.surfaceContainer),
        insideMargin = PaddingValues(horizontal = 4.dp, vertical = 14.dp),
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = MiuixTheme.colorScheme.primary)
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 16.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ControlCard(accessibilityEnabled: Boolean, onOpenAccessibility: () -> Unit) {
    if (Lead.reconnecting && !Lead.allowed && !Lead.asking) return
    if (Lead.reconnecting && Lead.asking) {
        TextButton("拒绝控制", { Lead.control(false) }, Modifier.fillMaxWidth())
        return
    }
    val (action, onAction) = when {
        Lead.allowed -> "撤销控制" to { Lead.control(false) }
        accessibilityEnabled -> "允许本次控制" to { Lead.control(true) }
        Lead.asking -> "开启无障碍并允许本次控制" to onOpenAccessibility
        else -> "设置无障碍权限" to onOpenAccessibility
    }
    if (Lead.asking) {
        DecisionCard(action, onAction, "拒绝控制") { Lead.control(false) }
    } else {
        TextButton(action, onAction, Modifier.fillMaxWidth(), minHeight = 50.dp, colors = ButtonDefaults.textButtonColorsPrimary())
    }
}

@Composable
private fun DecisionCard(accept: String, onAccept: () -> Unit, decline: String, onDecline: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(accept, onAccept, Modifier.fillMaxWidth(), minHeight = 50.dp, colors = ButtonDefaults.textButtonColorsPrimary())
        TextButton(decline, onDecline, Modifier.fillMaxWidth(), minHeight = 50.dp)
    }
}

private val qualities = listOf("speed" to "流畅", "balanced" to "均衡", "quality" to "高清")

@Composable
private fun SettingsPage(
    modifier: Modifier,
    config: SettingsData,
    onQualityChange: (String) -> Unit,
    onRelayChange: (Boolean) -> Unit,
    onBlockSelfControlChange: (Boolean) -> Unit,
    onImport: () -> Unit,
    onCheckUpdates: () -> Unit,
    onReset: () -> Unit,
) {
    val idle = Lead.stage == Stage.IDLE
    val divider = Modifier.padding(horizontal = 18.dp)
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            BasicComponent(
                title = config.link.substringBefore("/#"),
                summary = if (Lead.reconnecting) "等待对方重连" else Lead.transport.ifEmpty { Lead.stage.label },
                startAction = { Icon(MiuixIcons.Link, null, Modifier.padding(end = 14.dp), tint = MiuixTheme.colorScheme.primary) },
            )
        }
        Card(Modifier.fillMaxWidth()) {
            SuperDropdown(
                title = "默认画质",
                items = qualities.map { it.second },
                selectedIndex = qualities.indexOfFirst { it.first == Lead.quality }.takeIf { it >= 0 } ?: 1,
                enabled = idle,
                onSelectedIndexChange = { onQualityChange(qualities[it].first) },
            )
            HorizontalDivider(divider)
            SuperSwitch(title = "仅使用中继", checked = Lead.forceRelay, onCheckedChange = onRelayChange, enabled = idle)
            HorizontalDivider(divider)
            SuperSwitch(
                title = "禁止远程操作 Lead",
                checked = config.blockSelfControl,
                onCheckedChange = onBlockSelfControlChange,
                enabled = !Lead.importing,
            )
        }
        Card(Modifier.fillMaxWidth()) {
            SuperArrow(
                title = if (Lead.importing) "正在导入配置…" else "导入配置",
                enabled = idle && !Lead.importing && !ConfigStore.resetting,
                onClick = onImport,
            )
            if (config.source != null) {
                HorizontalDivider(divider)
                BasicComponent(
                    title = if (ConfigStore.checking) "正在检查配置更新…" else "检查配置更新",
                    enabled = idle && !Lead.importing && !ConfigStore.checking,
                    onClick = onCheckUpdates,
                )
            }
            HorizontalDivider(divider)
            BasicComponent(
                title = "重置邀请链接",
                titleColor = BasicComponentDefaults.titleColor(MiuixTheme.colorScheme.error),
                enabled = !Lead.importing && !ConfigStore.resetting,
                onClick = onReset,
            )
        }
    }
}
