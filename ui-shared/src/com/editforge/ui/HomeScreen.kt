package com.editforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.editforge.core.Workspace
import com.editforge.core.model.Canvas
import com.editforge.core.sync.SyncHub

/** Projects grid + "new project" in three aspect ratios. [syncCard] is the platform's pairing UI. */
@Composable
fun HomeScreen(
    workspace: Workspace,
    hub: SyncHub,
    logo: Painter,
    onOpen: (String) -> Unit,
    syncCard: @Composable () -> Unit,
) {
    val revision by workspace.revision.collectAsState()
    val peers by hub.peers.collectAsState()
    val status by hub.status.collectAsState()
    val projects = remember(revision) { workspace.projects() }
    Column(Modifier.fillMaxSize().background(Night).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrandLockup(logo, 34.dp)
            Grow()
            LivePill(if (peers.isEmpty()) status else "Live with " + peers.joinToString { it.name }, peers.isNotEmpty())
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            EmberButton("New 9:16", { onOpen(workspace.createProject("Untitled", Canvas.Vertical)) })
            QuietButton("16:9", { onOpen(workspace.createProject("Untitled", Canvas.Landscape)) })
            QuietButton("1:1", { onOpen(workspace.createProject("Untitled", Canvas.Square)) })
        }
        syncCard()
        SectionLabel("Projects · ${projects.size}")
        if (projects.isEmpty()) Text("No projects yet. Start one above, or connect a device that has some.", color = Mist)
        LazyVerticalGrid(GridCells.Adaptive(160.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth().weight(1f)) {
            items(projects, key = { it.id }) { p ->
                Column(
                    Modifier.clip(RoundedCornerShape(12.dp)).background(NightCard).border(1.dp, Color(0xFF232832), RoundedCornerShape(12.dp))
                        .clickable { onOpen(p.id) },
                ) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 10f)
                        .background(Brush.linearGradient(listOf(NightTop, Color(0xFF3D2216)))), contentAlignment = Alignment.Center) {
                        Text(p.canvas.aspectLabel, color = EmberTop, fontWeight = FontWeight.Bold)
                    }
                    Column(Modifier.padding(10.dp)) {
                        Text(p.name, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text("${p.clipCount} clips · ${formatTime(p.durationUs)}", color = Mist, fontSize = 12.sp)
                        TextButton(onClick = { workspace.deleteProject(p.id) }) { Text("Delete", color = Mist, fontSize = 12.sp) }
                    }
                }
            }
        }
    }
}
