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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amaan.parent.data.Protection
import com.amaan.parent.data.ProtectionAlert
import com.amaan.parent.data.Relink
import com.amaan.parent.data.RelinkLogic
import com.amaan.parent.data.RelinkStatus
import com.amaan.parent.data.ProtectionChild
import com.amaan.parent.data.ProtectionLogic
import com.amaan.parent.data.ProtectionState
import com.amaan.parent.data.RepoState

/**
 * «حالة الحماية» — its own section on the home screen, not a line inside a child's card.
 *
 * Everything it says comes from the relay's answer: the state, when the device was last heard from,
 * and the changes it recorded. The section never decides that a device is protected on its own, and
 * it never turns silence into "the app was removed".
 */
@Composable
fun ProtectionSection(
    state: RepoState,
    onOpen: () -> Unit
) {
    val protection = state.protection
    val now = if (protection.now > 0L) protection.now else System.currentTimeMillis()
    val overall = protection.worst()
    // A state read minutes ago is not the current state: when the app cannot reach the relay, the
    // section says so instead of showing the last answer as if it were live.
    val stale = ProtectionLogic.stale(protection.now, now)
    val line = when {
        protection.children.isEmpty() -> "لسه مفيش جهاز طفل مربوط"
        protection.children.size == 1 -> ProtectionLogic.lastSeenLine(protection.children.first().lastSeenAt, now)
        else -> "آخر اتصال بأحدث جهاز ${ProtectionLogic.ago(protection.children.maxOf { it.lastSeenAt }, now)}"
    }

    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
        SectionTitle(text = "حالة الحماية", icon = AmaanIcons.Shield)
        Surface(
            modifier = Modifier.fillMaxWidth().clickable { onOpen() },
            shape = RoundedCornerShape(18.dp),
            color = Color.White,
            border = androidx.compose.foundation.BorderStroke(1.dp, DesignColors.CardBorder)
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(stateTint(overall).copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        AmaanIcons.Shield,
                        contentDescription = null,
                        tint = stateTint(overall),
                        modifier = Modifier.size(24.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(
                        "متابعة اتصال جهاز الطفل وحالة الحماية",
                        fontSize = 12.sp,
                        color = DesignColors.MutedText
                    )
                    Text(
                        if (stale) ProtectionLogic.staleTitle(overall) else ProtectionLogic.title(overall),
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = stateTint(overall)
                    )
                    Text(
                        if (stale) ProtectionLogic.staleDetail(protection.now, now) else line,
                        fontSize = 11.sp,
                        color = DesignColors.MutedText
                    )
                }
                Text("عرض", fontSize = 12.sp, color = DesignColors.HeaderBottom, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** The full screen: state per child, last contact, last known place, alerts and what to do. */
@Composable
fun ProtectionScreen(
    state: RepoState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onRelinkRequest: (String) -> Unit,
    onRelinkCancel: (String) -> Unit,
    onRelinkApprove: (String) -> Unit,
    onRelinkReject: (String) -> Unit
) {
    val protection = state.protection
    val now = if (protection.now > 0L) protection.now else System.currentTimeMillis()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DesignColors.PageBackground)
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                AmaanIcons.Shield,
                contentDescription = null,
                tint = stateTint(protection.worst()),
                modifier = Modifier.size(28.dp)
            )
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text("حالة الحماية", fontWeight = FontWeight.Bold, fontSize = 20.sp, color = DesignColors.Navy)
                Text("متابعة اتصال جهاز الطفل وحالة الحماية", fontSize = 11.sp, color = DesignColors.MutedText)
            }
            TextButton(onClick = onRefresh) { Text("تحديث") }
            TextButton(onClick = onBack) { Text("رجوع") }
        }

        val stale = ProtectionLogic.stale(protection.now, now)
        if (stale && protection.known) {
            Surface(shape = RoundedCornerShape(18.dp), color = Color(0xFFFFF6E5)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("الحالة مش لحظية", fontWeight = FontWeight.Bold, color = Color(0xFF8A5A00))
                    Text(
                        ProtectionLogic.staleDetail(protection.now, now),
                        fontSize = 12.sp,
                        color = Color(0xFF8A5A00)
                    )
                }
            }
        }

        if (!protection.known) {
            Surface(shape = RoundedCornerShape(18.dp), color = Color.White) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("لسه ما وصلتش حالة", fontWeight = FontWeight.Bold, color = DesignColors.Navy)
                    Text(
                        "الشاشة بتعرض اللي الخادم بيقوله بس. اضغط «تحديث» — لو فضلت فاضية، اتأكد إن الجهاز متسجل وإن رابط الخادم صح.",
                        fontSize = 12.sp,
                        color = DesignColors.MutedText
                    )
                }
            }
        }

        if (protection.children.isEmpty() && protection.known) {
            Surface(shape = RoundedCornerShape(18.dp), color = Color.White) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("مفيش جهاز طفل مربوط", fontWeight = FontWeight.Bold, color = DesignColors.Navy)
                    Text(
                        "أضف طفل من الرئيسية، وبعد أول اتصال منه هتظهر حالته هنا.",
                        fontSize = 12.sp,
                        color = DesignColors.MutedText
                    )
                }
            }
        }

        for (child in protection.children) {
            ChildProtectionCard(
                child = child,
                now = now,
                code = state.relinkCode.takeIf { state.relinkDeviceId == child.deviceId },
                codeExpiresAt = state.relinkExpiresAt,
                onRelinkRequest = { onRelinkRequest(child.deviceId) },
                onRelinkCancel = { onRelinkCancel(child.deviceId) },
                onRelinkApprove = onRelinkApprove,
                onRelinkReject = onRelinkReject
            )
        }

        if (protection.children.isNotEmpty()) {
            val worst = protection.worst()
            if (worst != ProtectionState.PROTECTED) {
                Surface(shape = RoundedCornerShape(18.dp), color = Color.White) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("إزاي ترجّع الاتصال", fontWeight = FontWeight.Bold, color = DesignColors.Navy)
                        for ((index, step) in ProtectionLogic.instructions(worst).withIndex()) {
                            Text("${index + 1}. $step", fontSize = 12.sp, color = DesignColors.Navy)
                        }
                    }
                }
            }
        }

        ProtectionAlerts(protection = protection)
        Box(Modifier.height(16.dp))
    }
}

@Composable
private fun ChildProtectionCard(
    child: ProtectionChild,
    now: Long,
    code: String?,
    codeExpiresAt: Long,
    onRelinkRequest: () -> Unit,
    onRelinkCancel: () -> Unit,
    onRelinkApprove: (String) -> Unit,
    onRelinkReject: (String) -> Unit
) {
    Surface(shape = RoundedCornerShape(18.dp), color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(stateTint(child.state))
                )
                Text(
                    child.name,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = DesignColors.Navy,
                    modifier = Modifier.weight(1f).padding(start = 8.dp)
                )
                Text(ProtectionLogic.title(child.state), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = stateTint(child.state))
            }
            Text(ProtectionLogic.detail(child.state), fontSize = 12.sp, color = DesignColors.MutedText)
            Text(ProtectionLogic.lastSeenLine(child.lastSeenAt, now), fontSize = 12.sp, color = DesignColors.Navy)
            Text(ProtectionLogic.lastLocationLine(child, now), fontSize = 12.sp, color = DesignColors.MutedText)

            val relink = child.relink
            when {
                relink != null -> RelinkPanel(
                    child = child,
                    relink = relink,
                    code = code,
                    codeExpiresAt = codeExpiresAt,
                    now = now,
                    onCancel = onRelinkCancel,
                    onApprove = onRelinkApprove,
                    onReject = onRelinkReject
                )
                // Nothing to relink while the protection is working: the button would be a way to
                // break a healthy device.
                child.state == ProtectionState.STOPPED || child.state == ProtectionState.PAUSED ->
                    RelinkButton(text = "أعد الربط", onClick = onRelinkRequest)
            }
        }
    }
}

/**
 * The relink card: the code to enter on the child's phone, or — when a device claimed the code with
 * a different key — the decision itself, with the device's name and the time it tried.
 */
@Composable
private fun RelinkPanel(
    child: ProtectionChild,
    relink: Relink,
    code: String?,
    codeExpiresAt: Long,
    now: Long,
    onCancel: () -> Unit,
    onApprove: (String) -> Unit,
    onReject: (String) -> Unit
) {
    Surface(shape = RoundedCornerShape(14.dp), color = Color(0xFFF2F6FA)) {
        Column(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                RelinkLogic.statusLabel(relink),
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                color = DesignColors.Navy
            )
            Text(
                "الطلب بيخلص ${RelinkLogic.remaining(relink.expiresAt, now)}",
                fontSize = 11.sp,
                color = DesignColors.MutedText
            )

            if (relink.awaitingDecision) {
                Text(
                    RelinkLogic.approvalTitle(child.name),
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = DesignColors.Navy
                )
                for (line in RelinkLogic.approvalLines(relink, child.name)) {
                    Text("• $line", fontSize = 11.sp, color = DesignColors.MutedText)
                }
                if (relink.claimedAt > 0L) {
                    Text(
                        "وقت المحاولة: ${formatTime(relink.claimedAt / 1000L)}",
                        fontSize = 11.sp,
                        color = DesignColors.Navy
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RelinkButton(
                        text = "اربطه مكانه",
                        onClick = { onApprove(relink.id) },
                        modifier = Modifier.weight(1f)
                    )
                    RelinkButton(
                        text = "ارفض",
                        onClick = { onReject(relink.id) },
                        modifier = Modifier.weight(1f),
                        danger = true
                    )
                }
            } else {
                if (code != null) {
                    Text(
                        RelinkLogic.codeLabel(code),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = DesignColors.GreenText,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                    Text(
                        "صالح حتى ${formatTime(codeExpiresAt / 1000L)}",
                        fontSize = 11.sp,
                        color = DesignColors.MutedText
                    )
                }
                Text(
                    "افتح تطبيق أمان على موبايل ${child.name}، اختار «ربط جهاز»، وادخل الكود.",
                    fontSize = 11.sp,
                    color = DesignColors.Navy
                )
                RelinkButton(text = "إلغاء إعادة الربط", onClick = onCancel, danger = true)
            }
        }
    }
}

@Composable
private fun RelinkButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    danger: Boolean = false
) {
    Surface(
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onClick() },
        shape = RoundedCornerShape(12.dp),
        color = if (danger) Color(0xFFFDECEC) else DesignColors.NavyButton
    ) {
        Text(
            text,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = if (danger) Color(0xFFC62828) else Color.White,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp, horizontal = 12.dp)
        )
    }
}

@Composable
private fun ProtectionAlerts(protection: Protection) {
    if (protection.alerts.isEmpty()) return
    SectionTitle(text = "تنبيهات الحماية", icon = AmaanIcons.Shield)
    Surface(shape = RoundedCornerShape(18.dp), color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (alert in protection.alerts.take(12)) {
                AlertRow(alert = alert, protection = protection)
            }
        }
    }
}

@Composable
private fun AlertRow(alert: ProtectionAlert, protection: Protection) {
    val name = protection.forDevice(alert.deviceId)?.name ?: alert.deviceId.take(6)
    val text = when {
        alert.from == null -> "$name: بداية متابعة الحماية"
        alert.state == ProtectionState.PROTECTED -> "$name: رجع الاتصال"
        alert.state == ProtectionState.PAUSED -> "$name: انقطع الاتصال"
        alert.state == ProtectionState.STOPPED -> "$name: الحماية اتوقفت"
        else -> "$name: تغيّرت الحالة"
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(stateTint(alert.state))
        )
        Text(
            text,
            fontSize = 12.sp,
            color = DesignColors.Navy,
            modifier = Modifier.weight(1f).padding(start = 8.dp)
        )
        Text(
            ProtectionLogic.ago(alert.ts, protection.now.takeIf { it > 0L } ?: System.currentTimeMillis()),
            fontSize = 11.sp,
            color = DesignColors.MutedText
        )
    }
}

private fun stateTint(state: ProtectionState): Color = when (state) {
    ProtectionState.PROTECTED -> Color(0xFF1B6B3A)
    ProtectionState.PAUSED -> Color(0xFFB26A00)
    ProtectionState.STOPPED -> Color(0xFFC62828)
    ProtectionState.RELINKING -> Color(0xFF1565C0)
    ProtectionState.UNKNOWN -> DesignColors.MutedText
}
