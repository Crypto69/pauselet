package com.pauselet.core

/**
 * The fixed choices the reminder editor offers, the same on every platform so
 * the apps cannot quietly drift apart on which icons, intervals, or day order
 * the user is shown.
 */
object EditorCatalog {
    /** SF Symbol names, which is what the data file stores. */
    val symbols: List<String> = listOf(
        "bell", "figure.seated.side", "arrow.up.and.down.circle", "drop.fill",
        "figure.flexibility", "figure.walk", "pills.fill", "heart.fill",
        "lungs.fill", "eye.fill", "hand.raised.fill", "fork.knife",
        "moon.fill", "sun.max.fill", "phone.fill", "book.fill",
        "cross.case.fill", "dumbbell.fill", "timer", "wind",
    )

    /** Common intervals, in minutes, offered as presets before "Custom". */
    val intervalPresets: List<Int> = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 240)

    /** A weekday as the picker shows it. */
    data class Weekday(
        /** Apple `Calendar` numbering: 1 = Sunday … 7 = Saturday. */
        val number: Int,
        /** The one-letter button label. */
        val label: String,
        /** The full name, for accessibility. */
        val name: String,
    )

    /** Monday-first, the order the picker lays the buttons out in. */
    val weekdays: List<Weekday> = listOf(
        Weekday(2, "M", "Monday"),
        Weekday(3, "T", "Tuesday"),
        Weekday(4, "W", "Wednesday"),
        Weekday(5, "T", "Thursday"),
        Weekday(6, "F", "Friday"),
        Weekday(7, "S", "Saturday"),
        Weekday(1, "S", "Sunday"),
    )
}

/**
 * The About screen's shared copy and links, mirroring the README's opening.
 * Each platform adds one paragraph of its own about how it keeps the user's
 * data local.
 */
object AboutContent {
    const val EMAIL = "support@myaccessibility.ai"

    data class Link(val label: String, val symbol: String, val url: String)

    val links: List<Link> = listOf(
        Link("myaccessibility.ai", "globe", "https://myaccessibility.ai"),
        Link("YouTube", "play.rectangle", "https://www.youtube.com/@myaccessibility"),
        Link("Instagram", "camera", "https://www.instagram.com/myaccessibility"),
        Link("LinkedIn", "person.crop.square", "https://www.linkedin.com/in/chris-venter/"),
    )

    const val ORIGIN =
        "It was built for a wheelchair user who needs regular pressure " +
            "relief, so the central idea is that a medically important " +
            "prompt and a nice-to-have nudge should not feel the same. It " +
            "works just as well for anyone who wants to drink water, " +
            "stretch, take medication, or call their mum every Sunday."

    const val MORE_HEADING = "More from MyAccessibility.ai"

    const val NONPROFIT =
        "A nonprofit making free accessibility software, 3D print " +
            "files and resources for people with spinal cord injuries " +
            "and disabilities."

    const val FEEDBACK_PROMPT = "Questions or feedback:"

    // "Source available" rather than "open source": the PolyForm Noncommercial
    // licence restricts commercial use, which the OSI definition does not
    // allow an open-source licence to do.
    const val LICENCE =
        "Free to use and share for any noncommercial purpose. " +
            "Source available under the PolyForm Noncommercial licence."
}
