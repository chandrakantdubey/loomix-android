package app.loomix

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

@Composable
internal fun CheckInPanel(linked: StepTarget? = null, stepText: String? = null) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var due by remember { mutableLongStateOf(CheckIn.due(context)) }
    var quiet by remember { mutableStateOf(CheckIn.quiet(context)) }
    var changing by remember { mutableStateOf(false) }
    var minutes by remember { mutableIntStateOf(60) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun save() {
        busy = true
        scope.launch {
            runCatching { CheckIn.schedule(context, minutes, quiet, linked ?: CheckIn.target(context)?.takeIf { changing }) }
                .onSuccess { due = it; changing = false; error = null }
                .onFailure { error = "Check notification access and try again." }
            busy = false
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) save() else error = "Notifications are off. No check-in was added."
    }
    Label(if (linked == null) "One-time check-in" else "Step reminder", bold = true)
    if (stepText != null) Label(stepText, color = Mint)
    Label("A private reminder to return to Loomix. Android may delay it. Quiet hours and delays of 30 minutes or more skip delivery.", color = Soft)
    if (due > 0 && !changing) {
        val current = CheckIn.target(context)
        if (current != null) Label(if (linked == current) "For this step" else "For a saved step", color = Soft)
        Action("Change check-in", enabled = !busy) { changing = true }
        Label("Scheduled for ${DateFormat.getDateTimeInstance().format(Date(due))}", color = Mint)
        Action("Cancel check-in", enabled = !busy) {
            CheckIn.cancel(context)
            due = 0
        }
    } else {
        Choices("15 min" to (minutes == 15), "1 hour" to (minutes == 60), "1 day" to (minutes == 1440)) {
            minutes = listOf(15, 60, 1440)[it]
        }
        Action(if (quiet) "Quiet 10 pm – 8 am" else "Quiet hours off", enabled = !busy) { quiet = !quiet }
        val target = java.time.ZonedDateTime.now().plusMinutes(minutes.toLong())
        val silent = quiet && target.hour !in 8..21
        if (silent) Label("That time falls within quiet hours.", color = Apricot)
        if (changing) {
            Label("This replaces the current check-in.", color = Apricot)
            Action("Keep existing check-in", enabled = !busy) { changing = false }
        }
        Action(if (changing) "Replace check-in" else "Schedule check-in", enabled = !silent && !busy) {
            if (Build.VERSION.SDK_INT >= 33 && !CheckIn.permitted(context)) {
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else save()
        }
    }
    error?.let { Label(it, color = Apricot) }
}
