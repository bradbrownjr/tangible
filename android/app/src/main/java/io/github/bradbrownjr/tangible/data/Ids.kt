package io.github.bradbrownjr.tangible.data

import java.math.BigInteger
import java.security.SecureRandom

private const val CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

/** A new ID in the server's format, see `ulid_str` there: the time, then 80 random bits. */
internal fun newId(now: Long = System.currentTimeMillis()): String {
    val value = BigInteger.valueOf(now).shiftLeft(80).or(BigInteger(80, SecureRandom()))
    return (25 downTo 0).joinToString("") { CROCKFORD[value.shiftRight(it * 5).toInt() and 31].toString() }
}
