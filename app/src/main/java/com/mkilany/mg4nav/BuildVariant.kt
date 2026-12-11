package com.mkilany.mg4nav

/**
 * Build flag. build.sh flips PUBLIC to true for the public (GitHub) build, which carries no
 * API keys of anybody's: the TomTom key and the Open Charge Map key are then empty and each
 * user enters their own. Everything else, the Satellite style included, is the same as the
 * personal build; the satellite imagery needs no key.
 */
object BuildVariant { const val PUBLIC = false }
