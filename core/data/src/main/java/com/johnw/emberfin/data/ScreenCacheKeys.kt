package com.johnw.emberfin.data

/**
 * Keys of the browse screens' row cache ([RowCache]), one set per profile key
 * ([Account.key] = `<server id>/<user id>`). Kept in one place so a removed profile's rows can be
 * found again: a plain prefix doesn't cover them all (the tab keys put the profile last).
 */
object ScreenCacheKeys {
    fun home(profileKey: String, kids: Boolean): String = "home/$profileKey" + if (kids) "/kids" else ""

    fun tab(tabName: String, profileKey: String): String = "tab/$tabName/$profileKey"

    /** Whether [key] is one of [profileKey]'s cache keys. */
    fun belongsTo(key: String, profileKey: String): Boolean =
        key == home(profileKey, kids = false) ||
            key == home(profileKey, kids = true) ||
            (key.startsWith("tab/") && key.substringAfter("tab/").substringAfter('/', missingDelimiterValue = "") == profileKey)
}
