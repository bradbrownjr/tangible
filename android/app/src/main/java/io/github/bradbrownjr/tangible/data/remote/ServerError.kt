package io.github.bradbrownjr.tangible.data.remote

import com.squareup.moshi.Moshi
import retrofit2.HttpException

/**
 * The "detail" field Tangible puts in its error replies, or null when the reply
 * came from something else, such as a reverse proxy's own error page. It is text
 * for most errors and a list for validation errors.
 *
 * Reads the response body, so call it once per exception.
 */
internal fun HttpException.tangibleDetail(moshi: Moshi): Any? = runCatching {
    val body = response()?.errorBody()?.string().orEmpty()
    moshi.adapter(Map::class.java).fromJson(body)?.get("detail")
}.getOrNull()
