package com.omega.arabify

/**
 * A1 / UAX #9: a placeholder inside Arabic text is wrapped in FSI..PDI by default, so a Latin value or a
 * number cannot drag the neighbouring punctuation to the wrong side.
 *
 * It is a setting rather than a constant because an engine that does not implement isolates would render
 * them as boxes. A run that targets such an engine turns this off; nothing else should.
 */
object PlaceholderIsolation {
    var enabled: Boolean = true
}
