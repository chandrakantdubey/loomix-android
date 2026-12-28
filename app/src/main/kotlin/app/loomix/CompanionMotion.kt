package app.loomix

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize

internal fun focusPoint(position: Offset, size: IntSize) = Offset(
    (2f * position.x / size.width.coerceAtLeast(1) - 1f).coerceIn(-1f, 1f),
    (2f * position.y / size.height.coerceAtLeast(1) - 1f).coerceIn(-1f, 1f),
)

internal enum class Gesture { None, Nod, Celebrate, Present, Reconsider }

internal data class MotionCue(
    val topic: String,
    val plan: String?,
    val completed: Int,
    val finished: Boolean,
    val pending: Boolean,
    val replies: Int,
    val failed: Boolean,
) {
    fun transition(next: MotionCue): Gesture = when {
        topic != next.topic -> Gesture.None
        !failed && next.failed -> Gesture.Reconsider
        plan != null && plan == next.plan && next.completed > completed ->
            if (next.finished) Gesture.Celebrate else Gesture.Nod
        pending && !next.pending && next.replies > replies -> Gesture.Present
        else -> Gesture.None
    }
}

internal fun ConversationState.motionCue(): MotionCue {
    val plan = confirmed.topics.firstOrNull { it.id == topic.id }?.plan
    return MotionCue(topic.id, plan?.id, plan?.completedCount ?: 0, plan?.isComplete == true,
        pending, turns.size, error != null)
}
