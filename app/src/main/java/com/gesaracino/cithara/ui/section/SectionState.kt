package com.gesaracino.cithara.ui.section

/** What one screen section (Library, and later Home) shows. See [SectionAvailability.decide]. */
enum class SectionState {
    /** The section with its content, no notice. */
    DATA,

    /** The section with its content and the "Couldn't update" notice. */
    DATA_WITH_NOTICE,

    /**
     * The section with the part of its content that is saved on the phone and a one-line notice
     * ("Showing what's saved on this phone", or a screen-specific text). Fed from saved songs
     * by the screens that have them (OUX-2.04); [SectionAvailability.decide] never returns it.
     */
    DATA_SAVED_ONLY,

    /** The section (title, "See all") with the centered message "You're offline, and nothing is saved on your device yet". */
    UNAVAILABLE_OFFLINE,

    /** The section (title, "See all") with the "Couldn't update" notice only. */
    NOTICE_ONLY,

    /** The section (title, "See all") with the centered message "No content": the server answered with no items. */
    EMPTY,

    /** The section (title, "See all") with the centered message "Loading…": its first load has not finished. */
    LOADING,

    /** The section is not shown. */
    HIDDEN,
}
