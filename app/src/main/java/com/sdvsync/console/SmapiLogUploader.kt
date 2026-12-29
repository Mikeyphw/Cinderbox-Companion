package com.sdvsync.console

import com.sdvsync.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

/** SMAPI.Web LogParserController.PostAsync: POST /log, form input, redirect /log/{id}.
 * Never follow arbitrary redirects, retry POST automatically, or log uploaded content. */
internal object SmapiLogUploader {
    private const val URL = "https://smapi.io/log"
    private val client = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(60, TimeUnit.SECONDS).build()

    internal fun shareUrl(location: String?): String {
        val target = requireNotNull(location?.let { URL.toHttpUrl().resolve(it) }) { "SMAPI did not return a log URL" }
        require(target.scheme == "https" && target.host == "smapi.io" && target.port == 443 &&
            target.username.isEmpty() && target.password.isEmpty() &&
            target.encodedPath.matches(Regex("/log/[0-9a-fA-F]{32}")) &&
            target.query == null && target.fragment == null) { "Unexpected SMAPI upload response" }
        return target.toString()
    }

    suspend fun upload(bytes: ByteArray): String = withContext(Dispatchers.IO) {
        require(!BuildConfig.CBNX_LAB)
        require(bytes.size in 1..ConsoleLogFiles.MAX_UPLOAD_BYTES)
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        require(text.isNotBlank()) { "Log is empty" }
        val request = Request.Builder().url(URL)
            .post(FormBody.Builder().add("input", text).build()).build()
        client.newCall(request).execute().use { response ->
            check(response.code in setOf(302, 303)) { "SMAPI upload failed (HTTP ${response.code})" }
            shareUrl(response.header("Location"))
        }
    }
}
