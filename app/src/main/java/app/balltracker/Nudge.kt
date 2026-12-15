package app.balltracker

/**
 * One small offer, hung next to the ball. The weakest way to speak: silent, no turn,
 * gone if ignored. Shape follows andee's `Nudge` and Coco's "SUPPORT AVAILABLE" card:
 * a title, one line of *why now*, and one action.
 */
internal class Nudge(
    val app: String,
    val signal: String,
    /** What to resume, in the person's words; the guide re-plans from the current screen. */
    val goal: String,
    val title: String,
    val body: String,
    val createdAt: Long,
    val expiresAt: Long,
)
