package io.github.bradbrownjr.tangible.data.repo

import com.squareup.moshi.Moshi
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Adds the text to the fields to send if it is not what the form started with.
 * Null empties the field. Sending only these means that a form opened from an old
 * copy never overwrites what somebody else changed.
 */
internal fun MutableMap<String, Any?>.putChanged(name: String, typed: String?, old: String?) {
    val text = typed?.trim()?.ifEmpty { null }
    if (text != old?.trim()?.ifEmpty { null }) put(name, text)
}

/** Request body with exactly these fields. Moshi would leave out the nulls. */
internal fun Moshi.fieldsBody(fields: Map<String, Any?>): RequestBody =
    adapter(Any::class.java).serializeNulls().toJson(fields).toRequestBody("application/json".toMediaType())
