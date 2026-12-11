package com.mkilany.mg4nav

/**
 * Build flag. build.sh flips PUBLIC to true for the public (GitHub) build, which ships
 * without the Satellite map style because that imagery needs a personal Esri API key.
 */
object BuildVariant { const val PUBLIC = false }
