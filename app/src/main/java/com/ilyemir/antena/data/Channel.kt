package com.ilyemir.antena.data

/**
 * Tek bir televizyon kanalı.
 * [urls] sırasıyla birincil, gömülü yedek ve uzak listeden tazelenen yedek adresleri tutar.
 */
data class Channel(
    val number: Int,
    val name: String,
    val group: String,
    val tvgId: String?,
    val urls: List<String>,
    val isFavorite: Boolean,
    val favoriteOrder: Int,
    val userAgent: String? = null,
    val referrer: String? = null,
)
