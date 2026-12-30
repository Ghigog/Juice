package com.juice.ui.overlay

import android.graphics.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.juice.R
import com.juice.core.category.PaletteColour
import com.juice.core.economy.EconomyConfig
import com.juice.core.economy.ItemType as EconomyItemType
import com.juice.core.intake.GroqKey
import com.juice.core.intake.ItemType
import com.juice.core.model.Item
import com.juice.core.notify.plan
import com.juice.core.notify.routineDueNow
import com.juice.core.progression.Flavour
import com.juice.feedback.FeedbackEvent
import com.juice.groq.KeyCheck
import com.juice.settings.JuiceSettings
import com.juice.ui.GameSession
import com.juice.ui.Tier
import com.juice.ui.theme.FlavourTheme
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the header and reservoir show. Read from [GameSession.hud] so it follows the session's state. */
data class Hud(
    val juice: Long = 0,
    val level: Int = 1,
    val levelProgress: Float = 0f,
    val flavour: Flavour = Flavour.ELECTRIC_CITRUS,
    val fill: Float = 0f,
    val multiplier: Double = 1.0,
    val tier: Tier = Tier.THIRSTY,
    /** Juice across every category, for the KPIs screen. */
    val totalJuice: Long = 0,
    /** The open category's juice colour; null keeps the flavour's (Main with no colour chosen). */
    val colour: PaletteColour? = null,
) {
    val theme: FlavourTheme get() = FlavourTheme.of(flavour)
    val accent: Color get() = Color(colour?.accent ?: theme.accent)
    val deep: Color get() = Color(colour?.deep ?: theme.deep)

    fun baseXp(type: ItemType): Long = BASE_XP.getValue(type.toEconomy())

    fun worth(type: ItemType): Long = Math.round(baseXp(type) * multiplier)

    val multiplierLabel: String get() = multiplierLabel(multiplier)

    private companion object {
        val BASE_XP = EconomyConfig().baseXp
    }
}

/** The HUD for the open category [categoryId]: its own Juice, fill, multiplier and tier; level stays shared. */
fun GameSession.hud(categoryId: String, colour: PaletteColour? = null) =
    Hud(state(categoryId).juice, level, levelProgress, flavour, fill(categoryId), multiplier(categoryId), tier(categoryId), totalJuice, colour)

fun multiplierLabel(m: Double): String =
    if (m % 1.0 == 0.0) "${m.toInt()}x" else String.format(Locale.US, "%.1fx", m)

fun ItemType.toEconomy() = when (this) {
    ItemType.Note -> EconomyItemType.NOTE
    ItemType.Task -> EconomyItemType.TASK
    ItemType.List -> EconomyItemType.LIST
    ItemType.Goal -> EconomyItemType.GOAL
    ItemType.Project -> EconomyItemType.PROJECT
    ItemType.Routine -> EconomyItemType.ROUTINE
}

enum class LiquidTouchPhase { DOWN, MOVE, UP }

/** A finger on the centre card at [position] (card-local px) of a card [size] px wide and high. */
data class LiquidTouch(val phase: LiquidTouchPhase, val position: Offset, val size: Size)

/** What the overlay asks of its host: feedback, settings changes, closing, and the meter's clock. */
class OverlayActions(
    val feedback: (FeedbackEvent) -> Unit = {},
    val onSettingsChange: ((JuiceSettings) -> JuiceSettings) -> Unit = {},
    val onClose: () -> Unit = {},
    /** The carousel moved by [steps] cards; sloshes the reservoir. */
    val onScroll: (steps: Int) -> Unit = {},
    /** A finger touched the centre card; sloshes the reservoir under it. */
    val onLiquidTouch: (LiquidTouch) -> Unit = {},
    /** Called about once a second while the overlay is open. */
    val onTick: () -> Unit = {},
    /** Items for the Recap: active ones and those completed at or after the given instant. */
    val recapItems: suspend (since: Instant) -> List<Item> = { emptyList() },
    /** How hard the phone is being shaken right now, 0 to 3; read every frame while the meter is full. */
    val shake: () -> Float = { 0f },
    /** The full meter's juice was shaken until it burst; empties the meter and the reservoir. */
    val onErupt: () -> Unit = {},
    /** True while an eruption's juice is still coming out or in the air. */
    val spraying: () -> Boolean = { false },
    /** Draws that juice where it is outside the centre card, on a canvas with its origin at the card's top-left corner. */
    val drawSpray: (Canvas) -> Unit = {},
    /** Buzzes the phone at this strength (0..1) for a moment; called again and again while the juice builds and sprays. */
    val rumble: (strength: Float) -> Unit = {},
    /** The saved Groq key in its masked form (`abcd…1234`); null when none is saved. The full key is never exposed. */
    val groqKeyMasked: StateFlow<String?> = MutableStateFlow(null),
    /** Saves the pasted key and checks it off the main thread; [onChecked] gets the result on the main thread. */
    val onSaveGroqKey: (GroqKey, onChecked: (KeyCheck) -> Unit) -> Unit = { _, onChecked -> onChecked(KeyCheck.Works) },
    /** Forgets the saved key; Groq mode locks again. */
    val onRemoveGroqKey: () -> Unit = {},
)

/** A rising "+250 x2.4" over the card. */
data class FloatingText(val id: Long, val text: String)

/** A banner on show: [id] tells it from the one before, [tag] is its test tag. */
data class ShownBanner(val id: Long, val text: String, val tag: String)

/** Transient moments the host raises: the banner and the floating Juice amounts. */
class OverlayEffects {
    var banner by mutableStateOf<ShownBanner?>(null)
        private set
    val floats = mutableStateListOf<FloatingText>()
    private var nextId = 0L

    fun banner(text: String, tag: String = TAG_BANNER) {
        banner = ShownBanner(++nextId, text, tag)
    }

    fun clearBanner(id: Long) {
        if (banner?.id == id) banner = null
    }

    fun float(text: String) {
        floats += FloatingText(++nextId, text)
    }

    fun clearFloat(id: Long) {
        floats.removeAll { it.id == id }
    }
}

/** The documented type scale: every font size and line height in the overlay comes from here. */
object JuiceType {
    val Spurt = 64.sp
    val Stat = 34.sp
    val Title = 25.sp
    val SheetHeading = 20.sp
    val Dialogue = 18.sp
    val Name = 18.sp
    val Chat = 15.sp
    val Body = 14.sp
    val Button = 14.sp
    val Label = 13.sp
    val Caption = 12.sp
    val Badge = 11.sp

    val TitleLine = 30.sp
    /** The card title's line height as a ratio of its size (30/25), so lines never overlap as it shrinks. */
    val TitleLineRatio = 1.2.em
    /** The smallest size the card title shrinks to. */
    val CardTitleMin = Chat
    val DialogueLine = 26.sp
    val ChatLine = 21.sp
    val LabelLine = 13.sp
    val SheetHeadingLine = 20.sp
    val NameLine = 24.sp
    val BodyLine = 20.sp
    val CaptionLine = 17.sp
}

/** The documented corner radii. */
object JuiceShapes {
    val Card = RoundedCornerShape(30.dp)
    val Input = RoundedCornerShape(28.dp)
    val Pill = RoundedCornerShape(24.dp)
    val Bubble = RoundedCornerShape(16.dp)
    val Badge = RoundedCornerShape(14.dp)
    val Field = RoundedCornerShape(12.dp)
    val SheetTop = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)

    /** For anything whose radius is half its height: thin bars, round-ended pills and badges. */
    val Capsule = RoundedCornerShape(50)
}

/** The smallest height a person can reliably tap. */
val MinTouchTarget = 44.dp

/**
 * Makes the element clickable over at least [MinTouchTarget] tall, while the visible element after it in the
 * chain keeps its own height. No ripple, so it looks as it did before.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.touchTarget(
    onClick: () -> Unit,
    enabled: Boolean = true,
    /** Pass one to watch the press (for a pressed fill); otherwise the element keeps its own. */
    interactionSource: MutableInteractionSource? = null,
    /** When set, a single tap waits out the double-tap timeout before [onClick] fires. */
    onDoubleClick: (() -> Unit)? = null,
): Modifier = composed {
    val source = interactionSource ?: remember { MutableInteractionSource() }
    (if (onDoubleClick == null) clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
    else combinedClickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick, onDoubleClick = onDoubleClick))
        .heightIn(min = MinTouchTarget)
        .wrapContentHeight(Alignment.CenterVertically)
}

object JuiceColors {
    val Ink = Color(0xFF0B1A22)
    val Sheet = Color(0xFF14161F)
    val Toast = Color(0xE614161E)
    val Ok = Color(0xFF4ADE80)
    val No = Color(0xFFF87171)
    val Muted = Color(0xFFCBD5E1)

    /** The overlay ground's gradient stops, used by overlayTint. */
    val GroundTeal = Color(0xFF0F2E35)
    val GroundInk = Ink
    val GroundIndigo = Color(0xFF1A1838)

    fun white(alpha: Float) = Color.White.copy(alpha = alpha)

    fun of(type: ItemType) = when (type) {
        ItemType.Note -> Color(0xFF94A3B8)
        ItemType.Task -> Color(0xFF38BDF8)
        ItemType.List -> Color(0xFF22D3EE)
        ItemType.Goal -> Color(0xFFFBBF24)
        ItemType.Project -> Color(0xFFA78BFA)
        ItemType.Routine -> Color(0xFF34D399)
    }
}

@OptIn(ExperimentalTextApi::class)
val SpaceGrotesk = FontFamily(
    listOf(400, 500, 700).map { w ->
        Font(R.font.space_grotesk, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
    },
)

/** "Today 18:00", "Tomorrow 09:00" or "Fri 6 Mar 09:00", in the phone's zone. */
fun deadlineLabel(deadline: Instant, now: ZonedDateTime = ZonedDateTime.now()): String {
    val at = deadline.atZone(now.zone ?: ZoneId.systemDefault())
    val days = ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate())
    val time = at.format(DateTimeFormatter.ofPattern("HH:mm"))
    return when (days) {
        0L -> "Today $time"
        1L -> "Tomorrow $time"
        else -> at.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())) + " $time"
    }
}

const val TAG_REMINDER_LINE = "reminderLine"

/**
 * The card's reminder line: "Due today" for an untimed Routine due today whose 08:00 reminder has passed (a timed one already
 * says "Due Today 18:00" in its cadence line), otherwise "Will remind you: …" from [reminderLabel], or null for neither.
 */
@Composable
internal fun reminderLine(item: Item, clock: Clock): String? {
    if (routineDueNow(item, clock.instant(), clock.zone)) {
        return if (item.cadence?.time == null) stringResource(R.string.overlay_due_today) else null
    }
    return reminderLabel(item, clock)?.let { stringResource(R.string.overlay_will_remind, it) }
}

/** When [item]'s reminder will fire, as a [deadlineLabel]; null when [plan] schedules none. */
internal fun reminderLabel(item: Item?, clock: Clock): String? {
    val reminder = plan(item ?: return null, clock.instant(), clock.zone) ?: return null
    return deadlineLabel(reminder.at, ZonedDateTime.now(clock))
}
