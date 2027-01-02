package com.amaan.parent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amaan.parent.data.ChildView
import com.amaan.parent.data.ChildViews
import com.amaan.parent.data.RepoState
import com.amaan.parent.data.Protection
import com.amaan.parent.data.ProtectionLogic
import com.amaan.parent.data.ProtectionState

/* ------------------------------------------------------------------ palette */

/** The design's own colours, taken from the approved screen. */
object DesignColors {
    val HeaderTop = Color(0xFF08243D)
    val HeaderBottom = Color(0xFF0B5FA5)
    val BannerStart = Color(0xFFE6F7EC)
    val BannerEnd = Color(0xFFF3FCF6)
    val BannerLine = Color(0xFFBFE8CF)
    val GreenText = Color(0xFF1B6B3A)
    val GreenPill = Color(0xFFCDEFD8)
    val Navy = Color(0xFF0B2E4F)
    val NavyButton = Color(0xFF0B2E4F)
    val MutedText = Color(0xFF6B7A88)
    val CardBorder = Color(0xFFE3E9F0)
    val AlertWarn = Color(0xFFD32F2F)
    val AlertInfo = Color(0xFF1565C0)
    val PageBackground = Color(0xFFF2F6FA)
}

/**
 * The home screen exactly as the approved design: a gradient header, one household banner, the
 * children cards and the latest alerts. The map has its own tab now.
 *
 * Every value shown comes from [RepoState]: no invented batteries, no placeholder photos. A child
 * with no data says so, and the banner reports the real sync state instead of a green "fine" that
 * nothing backs.
 */
@Composable
fun HomeScreen(
    state: RepoState,
    onSelectChild: (String) -> Unit,
    onOpenChild: (String) -> Unit,
    onOpenLog: () -> Unit,
    onRefresh: () -> Unit,
    onOpenPhoto: (String?) -> Unit,
    onAddChild: () -> Unit,
    onAvatarPicked: (ByteArray, String?) -> Unit
) {
    // Which device the next picked picture belongs to: null is the parent's own account, a child id
    // is that child's card. The picker itself needs no permission on the gallery.
    var avatarTarget by remember { mutableStateOf<String?>(null) }
    val pickAvatar = rememberAvatarPicker { bytes ->
        onAvatarPicked(bytes, avatarTarget)
        avatarTarget = null
    }
    val kids = remember(state.children, state.events, state.deviceId) {
        ChildViews.all(state.children, state.events, state.deviceId)
    }
    val alerts = remember(state.events, kids) {
        state.events
            .filter { it.type == "alert" || it.type == "photo" }
            .sortedByDescending { it.createdAt }
            .take(4)
            .map { event ->
                event to (kids.firstOrNull { it.id == event.deviceId }?.name
                    ?: ChildViews.shortName(event.deviceId))
            }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DesignColors.PageBackground)
            .verticalScroll(rememberScrollState())
    ) {
        AmaanHeader(
            alertCount = alerts.size,
            deviceName = state.deviceName,
            avatarPath = state.avatars[state.deviceId],
            onOpenAlerts = onOpenLog,
            onRefresh = onRefresh,
            onPickAvatar = {
                avatarTarget = null
                pickAvatar()
            }
        )
        HouseholdBanner(
            state = state,
            childCount = kids.size,
            protection = state.protection
        )
        ChildrenSection(
            kids = kids,
            avatars = state.avatars,
            selectedId = state.selectedChildId,
            protection = state.protection,
            onSelect = onSelectChild,
            onOpen = onOpenChild,
            onAddChild = onAddChild,
            onPickAvatar = { id ->
                avatarTarget = id
                pickAvatar()
            }
        )
        AlertsSection(
            alerts = alerts,
            onOpenAll = onOpenLog,
            onOpenPhoto = onOpenPhoto
        )
        Box(Modifier.height(12.dp))
    }
}

/* ------------------------------------------------------------------- header */

@Composable
private fun AmaanHeader(
    alertCount: Int,
    deviceName: String,
    avatarPath: String?,
    onOpenAlerts: () -> Unit,
    onRefresh: () -> Unit,
    onPickAvatar: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(DesignColors.HeaderTop, DesignColors.HeaderBottom)
                )
            )
            .padding(start = 18.dp, end = 18.dp, top = 22.dp, bottom = 26.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Right side: the mark and the name.
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF123A5C)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        AmaanIcons.Shield,
                        contentDescription = null,
                        tint = Color(0xFFE8C77B),
                        modifier = Modifier.size(30.dp)
                    )
                }
                Column(modifier = Modifier.padding(start = 10.dp)) {
                    Text("أمان", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text("Amaan", color = Color(0xFFCFE3F5), fontSize = 13.sp)
                    Text("معاً.. لأمان أكبر", color = Color(0xFFA9C9E4), fontSize = 11.sp)
                }
            }

            // Left side: the bell with its badge, and the account avatar.
            Box {
                IconButtonBox(onClick = onOpenAlerts) {
                    Icon(Icons.Filled.Notifications, contentDescription = "التنبيهات", tint = Color.White)
                }
                if (alertCount > 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 2.dp, end = 2.dp)
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFE53935)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("$alertCount", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Row(
                modifier = Modifier
                    .padding(start = 8.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .clickable { onRefresh() },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(modifier = Modifier.clickable { onPickAvatar() }) {
                    AvatarImage(
                        path = avatarPath,
                        initials = initials(deviceName),
                        size = 38.dp,
                        background = Color(0xFFDCE9F6),
                        textColor = DesignColors.Navy
                    )
                }
                Icon(
                    Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    tint = Color(0xFFCFE3F5),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun IconButtonBox(onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(Color(0x22FFFFFF))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) { content() }
}

/* ------------------------------------------------------- household banner */

@Composable
private fun HouseholdBanner(state: RepoState, childCount: Int, protection: Protection) {
    val protectionState = protection.worst()
    val protectionKnown = protection.known && childCount > 0
    val healthy = if (protectionKnown) protectionState == ProtectionState.PROTECTED else state.sync.ok == true
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        shadowElevation = 2.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        listOf(DesignColors.BannerStart, DesignColors.BannerEnd)
                    )
                )
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (healthy) Color(0xFFCDEFD8) else Color(0xFFFFE0E0)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    AmaanIcons.Check,
                    contentDescription = null,
                    tint = if (healthy) DesignColors.GreenText else DesignColors.AlertWarn,
                    modifier = Modifier.size(26.dp)
                )
            }
            Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    when {
                        childCount == 0 -> "مفيش أجهزة مربوطة"
                        !protectionKnown && state.sync.ok == true -> "جاري التحقق من الحماية"
                        !protectionKnown -> "مفيش اتصال بالسيرفر"
                        protectionState == ProtectionState.PROTECTED -> "حماية أجهزة الأبناء شغالة"
                        protectionState == ProtectionState.PAUSED -> "فيه جهاز غير متصل"
                        protectionState == ProtectionState.STOPPED -> "الحماية متوقفة على جهاز"
                        else -> "حالة الحماية غير معروفة"
                    },
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = DesignColors.Navy
                )
                Text(
                    when {
                        childCount == 0 -> "اربط جهاز ابنك عشان الحماية تبدأ"
                        protectionKnown -> ProtectionLogic.detail(protectionState)
                        else -> state.sync.lastError ?: "جاري قراءة حالة الحماية من الخادم"
                    },
                    fontSize = 12.sp,
                    color = DesignColors.MutedText
                )
            }
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = if (healthy) DesignColors.GreenPill else Color(0xFFFFE3E3)
            ) {
                Text(
                    when {
                        !protectionKnown && healthy -> "اتصال سليم"
                        !protectionKnown -> "غير متاحة"
                        protectionState == ProtectionState.PROTECTED -> "محمي"
                        protectionState == ProtectionState.PAUSED -> "غير متصل"
                        protectionState == ProtectionState.STOPPED -> "متوقفة"
                        else -> "غير معروفة"
                    },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (healthy) DesignColors.GreenText else DesignColors.AlertWarn
                )
            }
        }
    }
}

/* ---------------------------------------------------------- children area */

@Composable
private fun ChildrenSection(
    kids: List<ChildView>,
    avatars: Map<String, String>,
    selectedId: String?,
    protection: Protection,
    onSelect: (String) -> Unit,
    onOpen: (String) -> Unit,
    onAddChild: () -> Unit,
    onPickAvatar: (String) -> Unit
) {
    SectionTitle(text = "أبناؤنا", icon = Icons.Filled.Person)
    if (kids.isEmpty()) {
        EmptyCard(
            title = "لسه مفيش أبناء مربوطين",
            body = "اربط جهاز ابنك عشان تبدأ المتابعة: هنولّد رمز، تكتبه في تطبيق الطفل على موبايله.",
            actionLabel = "إضافة طفل",
            onAction = onAddChild
        )
        return
    }
    Column(
        modifier = Modifier.padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        kids.forEach { child ->
            ChildCard(
                child = child,
                avatarPath = avatars[child.id],
                selected = child.id == selectedId,
                protectionState = protection.forDevice(child.id)?.state,
                onSelect = { onSelect(child.id) },
                onOpen = { onOpen(child.id) },
                onPickAvatar = { onPickAvatar(child.id) }
            )
        }
        AddChildButton(onAddChild)
    }
}

/** The one obvious way to add another child, on every screen that lists children. */
@Composable
fun AddChildButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().clickable { onClick() },
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFFE8F0F8),
        border = androidx.compose.foundation.BorderStroke(1.dp, DesignColors.HeaderBottom)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "+  إضافة طفل",
                color = DesignColors.HeaderBottom,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
        }
    }
}

@Composable
private fun ChildCard(
    child: ChildView,
    avatarPath: String?,
    selected: Boolean,
    protectionState: ProtectionState? = null,
    onSelect: () -> Unit,
    onOpen: () -> Unit,
    onPickAvatar: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onSelect() },
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = androidx.compose.foundation.BorderStroke(
            if (selected) 1.5.dp else 1.dp,
            if (selected) DesignColors.HeaderBottom else DesignColors.CardBorder
        ),
        shadowElevation = if (selected) 4.dp else 1.dp
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The child's own picture when one is set, and the initials when it is not:
                // nothing here is invented, and tapping the circle sets or replaces it.
                Box(modifier = Modifier.clickable { onPickAvatar() }) {
                    AvatarImage(
                        path = avatarPath,
                        initials = initials(child.name),
                        size = 52.dp,
                        background = Color(0xFFDCE9F6),
                        textColor = DesignColors.Navy
                    )
                }
                Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(child.name, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = DesignColors.Navy)
                    Text("جهاز الطفل المرتبط", fontSize = 11.sp, color = DesignColors.MutedText)
                }
                StatusPill(state = protectionState)
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp)
                    .height(1.dp)
                    .background(DesignColors.CardBorder)
            )

            Row(modifier = Modifier.fillMaxWidth()) {
                ChildStat(
                    label = "البطارية",
                    value = child.battery?.let { "$it٪" } ?: "—",
                    modifier = Modifier.weight(1f)
                )
                StatDivider()
                ChildStat(
                    label = "الموقع",
                    value = child.location?.let { "آخر موقع" } ?: "—",
                    modifier = Modifier.weight(1f)
                )
                StatDivider()
                ChildStat(
                    label = "آخر تحديث",
                    value = child.lastSeenAt.takeIf { it > 0 }?.let { relativeTime(it) } ?: "—",
                    modifier = Modifier.weight(1f)
                )
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .clickable { onOpen() },
                shape = RoundedCornerShape(14.dp),
                color = DesignColors.NavyButton
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 11.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Filled.LocationOn,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        "  عرض التفاصيل",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun ChildStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = DesignColors.Navy, maxLines = 1)
        Text(label, fontSize = 10.sp, color = DesignColors.MutedText, maxLines = 1)
    }
}

@Composable
private fun StatDivider() {
    Box(
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .height(30.dp)
            .background(DesignColors.CardBorder)
            .size(width = 1.dp, height = 30.dp)
    )
}

@Composable
private fun StatusPill(state: ProtectionState?) {
    val protected = state == ProtectionState.PROTECTED
    val label = when (state) {
        ProtectionState.PROTECTED -> "متصل"
        ProtectionState.PAUSED -> "غير متصل"
        ProtectionState.STOPPED -> "الحماية متوقفة"
        ProtectionState.UNKNOWN, null -> "الحالة غير معروفة"
    }
    val tint = if (protected) DesignColors.GreenText else DesignColors.AlertWarn
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (protected) DesignColors.GreenPill else Color(0xFFFFE3E3)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(tint)
            )
            Text(
                "  $label",
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = tint
            )
        }
    }
}

/* ------------------------------------------------------------- alert list */

@Composable
private fun AlertsSection(
    alerts: List<Pair<com.amaan.parent.data.AmEvent, String>>,
    onOpenAll: () -> Unit,
    onOpenPhoto: (String?) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("آخر التنبيهات", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = DesignColors.Navy, modifier = Modifier.weight(1f))
        TextButton(onClick = onOpenAll) {
            Text("عرض الكل", fontSize = 12.sp, color = DesignColors.HeaderBottom)
            Icon(Icons.Filled.KeyboardArrowLeft, contentDescription = null, tint = DesignColors.HeaderBottom, modifier = Modifier.size(16.dp))
        }
    }
    if (alerts.isEmpty()) {
        EmptyCard(
            title = "مفيش تنبيهات لسه",
            body = "أي تنبيه أو صورة من جهاز ابنك هتظهر هنا باسمه."
        )
        return
    }
    Column(
        modifier = Modifier.padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        alerts.forEach { (event, childName) ->
            AlertRow(event = event, childName = childName, onOpen = { onOpenPhoto(event.photoPath) })
        }
    }
}

@Composable
private fun AlertRow(
    event: com.amaan.parent.data.AmEvent,
    childName: String,
    onOpen: () -> Unit
) {
    val danger = event.type == "alert"
    Surface(
        modifier = Modifier.fillMaxWidth().clickable { onOpen() },
        shape = RoundedCornerShape(16.dp),
        color = if (danger) Color(0xFFFFF6F5) else Color(0xFFF4F8FD),
        border = androidx.compose.foundation.BorderStroke(1.dp, DesignColors.CardBorder)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PhotoThumb(event.photoPath, size = 46)
            Column(modifier = Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(
                    eventDetail(event),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = DesignColors.Navy,
                    maxLines = 2
                )
                Text(
                    "$childName • ${relativeTime(eventTime(event))}",
                    fontSize = 11.sp,
                    color = DesignColors.MutedText
                )
            }
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(if (danger) DesignColors.AlertWarn else DesignColors.AlertInfo),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (danger) Icons.Filled.Warning else Icons.Filled.List,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/* ------------------------------------------------------------ shared bits */

@Composable
private fun SectionTitle(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = DesignColors.Navy, modifier = Modifier.weight(1f))
        Icon(icon, contentDescription = null, tint = DesignColors.HeaderBottom, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun EmptyCard(
    title: String,
    body: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = androidx.compose.foundation.BorderStroke(1.dp, DesignColors.CardBorder)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 26.dp, horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFEDF3F9)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.Person, contentDescription = null, tint = DesignColors.HeaderBottom, modifier = Modifier.size(24.dp))
            }
            Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = DesignColors.Navy, modifier = Modifier.padding(top = 10.dp))
            Text(
                body,
                fontSize = 12.sp,
                color = DesignColors.MutedText,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp)
            )
            if (actionLabel != null && onAction != null) {
                Surface(
                    modifier = Modifier.padding(top = 12.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = DesignColors.Navy
                ) {
                    TextButton(onClick = onAction) {
                        Text(actionLabel, color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

/** Two letters at most, from the first two words of a name. */
internal fun initials(name: String): String {
    val parts = name.trim().split(" ").filter { it.isNotBlank() }
    val letters = parts.take(2).mapNotNull { it.firstOrNull() }.joinToString("")
    return letters.ifBlank { "؟" }
}

/**
 * The children tab: the same cards as the home screen, with nothing else competing for attention.
 * This is where the "add a child" button will live.
 */
@Composable
fun ChildrenTab(
    state: RepoState,
    onSelectChild: (String) -> Unit,
    onOpenChild: (String) -> Unit,
    onAddChild: () -> Unit,
    onAvatarPicked: (ByteArray, String?) -> Unit
) {
    // The same picture rules as the home screen: the target is the child whose card was tapped.
    var avatarTarget by remember { mutableStateOf<String?>(null) }
    val pickAvatar = rememberAvatarPicker { bytes ->
        onAvatarPicked(bytes, avatarTarget)
        avatarTarget = null
    }
    val kids = remember(state.children, state.events, state.deviceId) {
        ChildViews.all(state.children, state.events, state.deviceId)
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DesignColors.PageBackground)
            .verticalScroll(rememberScrollState())
    ) {
        SectionTitle(text = "أبناؤنا", icon = Icons.Filled.Person)
        if (kids.isEmpty()) {
            EmptyCard(
                title = "لسه مفيش أبناء مربوطين",
                body = "اربط جهاز ابنك عشان تبدأ المتابعة: هنولّد رمز، تكتبه في تطبيق الطفل على موبايله.",
                actionLabel = "إضافة طفل",
                onAction = onAddChild
            )
        } else {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                kids.forEach { child ->
                    ChildCard(
                        child = child,
                        avatarPath = state.avatars[child.id],
                        selected = child.id == state.selectedChildId,
                        protectionState = state.protection.forDevice(child.id)?.state,
                        onSelect = { onSelectChild(child.id) },
                        onOpen = { onOpenChild(child.id) },
                        onPickAvatar = {
                            avatarTarget = child.id
                            pickAvatar()
                        }
                    )
                }
                AddChildButton(onAddChild)
            }
        }
        Box(Modifier.height(12.dp))
    }
}
