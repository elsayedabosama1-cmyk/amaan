package com.amaan.parent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amaan.parent.data.RepoState

/**
 * Adding a child, on the protocol the relay actually has: the parent's app asks the relay for an
 * 8-character code, and the child's app enters that code to join this household. The code lives ten
 * minutes and only works once.
 *
 * The opposite direction (the child's app shows a code and the parent types it) does not exist in
 * the relay: /v1/pair/claim is child-only. Adding it would mean a new endpoint, which is a protocol
 * change, so this screen follows what exists instead of pretending otherwise.
 */
@Composable
fun AddChildScreen(
    state: RepoState,
    onStartPairing: () -> Unit,
    onBack: () -> Unit
) {
    val code = state.pairCode
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DesignColors.PageBackground)
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .background(DesignColors.Navy, RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                androidx.compose.material3.Icon(
                    Icons.Filled.Person,
                    contentDescription = null,
                    tint = Color.White
                )
            }
            Text(
                "  إضافة طفل",
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                color = DesignColors.Navy,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onBack) { Text("رجوع") }
        }

        Surface(shape = RoundedCornerShape(20.dp), color = Color.White) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "١. اضغط «توليد رمز» هنا.\n٢. افتح تطبيق أمان على موبايل ابنك واختار «ربط جهاز».\n٣. اكتب الرمز اللي هيظهر هنا في تطبيق الطفل.",
                    fontSize = 13.sp,
                    color = DesignColors.Navy,
                    textAlign = TextAlign.Right,
                    modifier = Modifier.fillMaxWidth()
                )

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (code == null) Color(0xFFEDF3F9) else DesignColors.GreenPill
                ) {
                    Text(
                        code ?: "— — — — — — — —",
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 14.dp),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (code == null) DesignColors.MutedText else DesignColors.GreenText
                    )
                }

                if (code != null && state.pairExpiresAt > 0L) {
                    Text(
                        "صالح حتى ${formatTime(state.pairExpiresAt)}",
                        fontSize = 11.sp,
                        color = DesignColors.MutedText
                    )
                }

                Surface(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = DesignColors.Navy
                ) {
                    TextButton(onClick = onStartPairing) {
                        Text(
                            if (code == null) "توليد رمز" else "رمز جديد",
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Text(
                    "الرمز بيشتغل مرة واحدة وبينتهي بعد ١٠ دقايق. لو خلص، ولّد واحد جديد من هنا.",
                    fontSize = 11.sp,
                    color = DesignColors.MutedText,
                    textAlign = TextAlign.Center
                )
            }
        }

        if (state.children.isNotEmpty()) {
            Surface(shape = RoundedCornerShape(20.dp), color = Color.White) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("الأبناء الحاليين", fontWeight = FontWeight.Bold, color = DesignColors.Navy)
                    state.children.forEach { child ->
                        Text(
                            "• ${child.name ?: child.id.take(6)}",
                            fontSize = 13.sp,
                            color = DesignColors.MutedText
                        )
                    }
                }
            }
        }
    }
}

