package com.johnw.emberfin.data

import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Per-profile options kept on this TV only: kids mode (a simplified Home; the server's parental
 * rating policy is what actually limits the content) and an optional 4-digit PIN that guards
 * opening the profile and changing its options. Stored apart from the account, so a profile that
 * has to sign in again keeps them.
 */
@Serializable
data class ProfileLock(
    val kids: Boolean = false,
    val pinHash: String? = null,
    val pinSalt: String? = null,
    /** Wrong PINs in a row (see [PinGuard]). */
    val failedAttempts: Int = 0,
    /** Wall-clock ms until which the PIN pad refuses tries; 0 = not locked. */
    val lockedUntil: Long = 0,
    /**
     * The saved lock couldn't be read, so there may have been a PIN: the profile counts as locked
     * and no PIN opens it. Signing in to the profile again clears this (see [AccountStore.upsertAndActivate]).
     */
    val unreadable: Boolean = false,
    /**
     * Whether this profile may delete titles from the server. Kept here and not in the app's
     * settings: those are part of Google's backup and PINs aren't, so a restored TV would allow
     * deleting without its [deleteLock].
     */
    val allowDelete: Boolean = false,
    /** The PIN asked before every delete, with its own wrong-try counter. Separate from the profile's own PIN. */
    val deleteLock: ProfileLock? = null,
) {
    val canDelete: Boolean get() = allowDelete && !kids && !unreadable

    val hasDeletePin: Boolean get() = deleteLock?.hasPin == true

    fun withDeletePin(pin: String?): ProfileLock = copy(deleteLock = pin?.let { ProfileLock().withPin(it) })

    val hasPin: Boolean get() = unreadable || (pinHash != null && pinSalt != null)

    fun checkPin(pin: String): Boolean = !unreadable && hasPin && Pin.hash(pin, pinSalt!!) == pinHash

    fun withPin(pin: String?): ProfileLock =
        if (pin == null) copy(pinHash = null, pinSalt = null, failedAttempts = 0, lockedUntil = 0, unreadable = false)
        else Pin.newSalt().let { salt ->
            copy(pinHash = Pin.hash(pin, salt), pinSalt = salt, failedAttempts = 0, lockedUntil = 0, unreadable = false)
        }

    companion object {
        val Unreadable = ProfileLock(unreadable = true)
    }
}

/**
 * Slows down guessing a 4-digit PIN: after [FREE_TRIES] wrong PINs in a row the pad locks for
 * 30 s, and every further wrong PIN doubles the wait, up to 5 minutes. A right PIN resets it.
 */
object PinGuard {
    const val FREE_TRIES = 5
    const val BASE_LOCK_MS = 30_000L
    const val MAX_LOCK_MS = 5 * 60_000L

    sealed interface Outcome {
        /** The lock to save (the attempt counter changed). */
        val lock: ProfileLock
        data class Accepted(override val lock: ProfileLock) : Outcome
        /** Wrong PIN; [waitMs] > 0 when this try started a lock-out. */
        data class Wrong(override val lock: ProfileLock, val waitMs: Long) : Outcome
        /** Still locked out: the PIN wasn't checked. */
        data class Locked(override val lock: ProfileLock, val waitMs: Long) : Outcome
    }

    fun waitMs(lock: ProfileLock, now: Long): Long = (lock.lockedUntil - now).coerceAtLeast(0)

    fun attempt(lock: ProfileLock, pin: String, now: Long): Outcome {
        val wait = waitMs(lock, now)
        if (wait > 0) return Outcome.Locked(lock, wait)
        if (lock.checkPin(pin)) return Outcome.Accepted(lock.copy(failedAttempts = 0, lockedUntil = 0))
        val failed = lock.failedAttempts + 1
        val lockMs = lockMs(failed)
        return Outcome.Wrong(lock.copy(failedAttempts = failed, lockedUntil = if (lockMs > 0) now + lockMs else 0), lockMs)
    }

    /** How long the pad locks after the [failed]-th wrong PIN in a row (0 = not yet). */
    fun lockMs(failed: Int): Long {
        if (failed < FREE_TRIES) return 0
        val doublings = (failed - FREE_TRIES).coerceAtMost(10)
        return (BASE_LOCK_MS shl doublings).coerceAtMost(MAX_LOCK_MS)
    }

    /** "30 s" / "4 min 10 s" for the PIN pad. */
    fun describe(waitMs: Long): String {
        val s = ((waitMs + 999) / 1000).coerceAtLeast(1)
        return if (s < 60) "$s s" else if (s % 60 == 0L) "${s / 60} min" else "${s / 60} min ${s % 60} s"
    }
}

/** PIN hashing. A 4-digit PIN is a convenience lock, not a password: this only keeps it out of plain sight. */
object Pin {
    const val LENGTH = 4

    fun isValid(pin: String): Boolean = pin.length == LENGTH && pin.all { it in '0'..'9' }

    fun newSalt(): String = ByteArray(16).also { SecureRandom().nextBytes(it) }.toHex()

    fun hash(pin: String, salt: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        var bytes = (salt + ":" + pin).toByteArray()
        repeat(10_000) { bytes = md.digest(bytes) }
        return bytes.toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
