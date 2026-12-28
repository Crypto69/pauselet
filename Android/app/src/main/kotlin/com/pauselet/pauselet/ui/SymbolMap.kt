package com.pauselet.pauselet.ui

import androidx.annotation.DrawableRes
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import com.pauselet.pauselet.R

/**
 * Maps the SF Symbol names stored in the data file onto Google's Material
 * Symbols (Apache 2.0, fetched by `Android/scripts/fetch_icons.sh`), with the
 * same choices as the Windows app. SF Symbols are licensed for Apple platforms
 * only.
 *
 * The names stay in the file untouched, so a data.json moved between platforms
 * keeps every icon; only the drawing differs. Anything unmapped shows a bell.
 */
object SymbolMap {
    private val drawables: Map<String, Int> = mapOf(
        // Tiers.
        "circle.dotted" to R.drawable.ic_motion_photos_on,
        "bell" to R.drawable.ic_notifications,
        "bell.badge" to R.drawable.ic_notifications_unread,
        "exclamationmark.triangle.fill" to R.drawable.ic_warning_fill,

        // The editor's picker, and what the other platforms' pickers add.
        "figure.seated.side" to R.drawable.ic_airline_seat_recline_extra,
        "arrow.up.and.down.circle" to R.drawable.ic_swap_vertical_circle,
        "drop.fill" to R.drawable.ic_water_drop_fill,
        "figure.flexibility" to R.drawable.ic_sports_gymnastics,
        "figure.mind.and.body" to R.drawable.ic_self_improvement,
        "figure.walk" to R.drawable.ic_directions_walk,
        "figure.stand" to R.drawable.ic_accessibility_new,
        "dumbbell.fill" to R.drawable.ic_fitness_center,
        "eye" to R.drawable.ic_visibility,
        "eye.fill" to R.drawable.ic_visibility,
        "hand.raised.fill" to R.drawable.ic_front_hand,
        "cross.case.fill" to R.drawable.ic_medical_services_fill,
        "wind" to R.drawable.ic_air,
        "cup.and.saucer.fill" to R.drawable.ic_local_cafe_fill,
        "fork.knife" to R.drawable.ic_restaurant_fill,
        "pills.fill" to R.drawable.ic_medication_fill,
        "heart.fill" to R.drawable.ic_favorite_fill,
        "lungs.fill" to R.drawable.ic_pulmonology_fill,
        "brain.head.profile" to R.drawable.ic_psychology_fill,
        "moon.fill" to R.drawable.ic_bedtime_fill,
        "sun.max.fill" to R.drawable.ic_light_mode_fill,
        "alarm" to R.drawable.ic_alarm,
        "clock" to R.drawable.ic_schedule,
        "timer" to R.drawable.ic_timer,
        "calendar" to R.drawable.ic_calendar_month,
        "book.fill" to R.drawable.ic_menu_book_fill,
        "phone.fill" to R.drawable.ic_call_fill,
        "envelope.fill" to R.drawable.ic_mail,
        "gamecontroller.fill" to R.drawable.ic_sports_esports,
        "music.note" to R.drawable.ic_music_note,
        "leaf.fill" to R.drawable.ic_eco,
        "pawprint.fill" to R.drawable.ic_pets,
        "house.fill" to R.drawable.ic_home,
        "desktopcomputer" to R.drawable.ic_desktop_windows,
        "keyboard" to R.drawable.ic_keyboard,
        "hands.sparkles.fill" to R.drawable.ic_clean_hands,
        "sparkles" to R.drawable.ic_auto_awesome,

        // The About screen's links.
        "globe" to R.drawable.ic_public,
        "play.rectangle" to R.drawable.ic_smart_display,
        "camera" to R.drawable.ic_photo_camera,
        "person.crop.square" to R.drawable.ic_account_box,
    )

    val names: Set<String> get() = drawables.keys

    @DrawableRes
    fun drawable(sfSymbol: String): Int = drawables[sfSymbol] ?: R.drawable.ic_notifications

    /** What a screen reader calls an icon in the picker. */
    fun spokenName(sfSymbol: String): String = when (sfSymbol) {
        "bell" -> "Bell"
        "figure.seated.side" -> "Reclining seat"
        "arrow.up.and.down.circle" -> "Up and down"
        "drop.fill" -> "Water drop"
        "figure.flexibility" -> "Stretching"
        "figure.walk" -> "Walking"
        "pills.fill" -> "Medication"
        "heart.fill" -> "Heart"
        "lungs.fill" -> "Lungs"
        "eye.fill" -> "Eye"
        "hand.raised.fill" -> "Hand"
        "fork.knife" -> "Meal"
        "moon.fill" -> "Moon"
        "sun.max.fill" -> "Sun"
        "phone.fill" -> "Phone"
        "book.fill" -> "Book"
        "cross.case.fill" -> "First aid"
        "dumbbell.fill" -> "Dumbbell"
        "timer" -> "Timer"
        "wind" -> "Wind"
        else -> sfSymbol.replace('.', ' ')
    }
}

/** A stored symbol. Decorative unless [description] says otherwise. */
@Composable
fun Symbol(
    name: String,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    description: String? = null,
) = Icon(painterResource(SymbolMap.drawable(name)), description, modifier, tint)

/** One of the app's own icons. Decorative unless [description] says otherwise. */
@Composable
fun Glyph(
    @DrawableRes id: Int,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    description: String? = null,
) = Icon(painterResource(id), description, modifier, tint)
