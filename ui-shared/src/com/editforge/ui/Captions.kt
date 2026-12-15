package com.editforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.editforge.core.model.Cue
import com.editforge.core.model.Project
import kotlinx.coroutines.flow.StateFlow

/** Where auto captions are: downloading, listening, done (with how many) or failed. */
data class CaptionJob(val progress: Float, val message: String, val error: String? = null, val running: Boolean = true, val added: Int? = null)

/** Speech to captions on this device (Windows: whisper.cpp). */
interface AutoCaptions {
    val job: StateFlow<CaptionJob?>
    /** About how many MB the first run downloads; 0 once everything is here. */
    val downloadMb: Int
    /** Listens to the project's sound and hands the captions to [onCues] (on a background thread). */
    fun start(project: Project, onCues: (List<Cue>) -> Unit)
    fun cancel()
    fun dismiss()
}

/** Asks before the one-time download, then shows progress and the result. */
@Composable
internal fun CaptionsSheet(tool: AutoCaptions, job: CaptionJob?, onStart: () -> Unit, onClose: () -> Unit, modifier: Modifier) {
    Column(
        modifier.width(420.dp).clip(RoundedCornerShape(16.dp)).background(NightRaised).border(1.dp, Line, RoundedCornerShape(16.dp)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(when { job == null -> "Auto captions"; job.error != null -> "Couldn't make captions"; job.running -> "Making captions"; else -> "Captions added" },
            fontSize = 20.sp, fontWeight = FontWeight.Bold)
        when {
            job == null -> {
                Text("Listens to the project's sound and writes what's said as captions on a new Captions track, " +
                    "timed to the speech. It runs on this computer: nothing is uploaded.", color = Mist, fontSize = 13.sp)
                if (tool.downloadMb > 0) Text("The first time, it downloads the speech model and program (about ${tool.downloadMb} MB).",
                    color = Mist, fontSize = 13.sp)
                Text("You can fix any word afterwards by selecting its caption.", color = Mist, fontSize = 13.sp)
            }
            job.error != null -> Text(job.error, color = Mist, fontSize = 13.sp)
            job.running -> {
                LinearProgressIndicator(progress = { job.progress }, color = Ember, trackColor = NightCard,
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)))
                Text("${(job.progress * 100).toInt()}% · ${job.message}", color = Mist, fontSize = 13.sp, modifier = Modifier.testTag("captions-progress"))
            }
            else -> Text(if (job.added == 0) "No speech was found in the project's sound." else
                "${job.added} captions are on a new Captions track. Select one to fix a word or change the style for all of them.",
                color = Mist, fontSize = 13.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                job == null -> {
                    EmberButton(if (tool.downloadMb > 0) "Download and start" else "Start", onStart, modifier = Modifier.testTag("captions-start"))
                    QuietButton("Cancel", onClose)
                }
                job.running -> QuietButton("Stop", { tool.cancel() })
                else -> QuietButton("Close", onClose, modifier = Modifier.testTag("captions-close"))
            }
        }
    }
}
