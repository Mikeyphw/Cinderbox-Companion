package com.sdvsync.rootprofiles

import android.content.Context
import com.sdvsync.cinderbox.CinderboxInstallationAdapter
import com.sdvsync.download.GitHubReleaseChecker
import com.sdvsync.download.GitHubReleaseInfo
import com.sdvsync.download.SmapiTransactionalInstaller
import com.sdvsync.download.VerifiedReleaseAsset
import com.sdvsync.installation.InstallationLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.coroutineContext

internal data class NativeReleaseSpec(
    val apk: String, val version: String, val commit: String, val tag: String,
    val archiveSha: String, val coreName: String, val coreSha: String
) {
    companion object {
        fun from(fields: Map<String, String>): NativeReleaseSpec {
            fun hex(key: String, size: Int) = requireNotNull(fields[key]).also {
                require(it.matches(Regex("[0-9a-f]{$size}"))) { "Invalid qualified runtime fingerprint" }
            }
            val version = requireNotNull(fields["native_version"])
            require(version in setOf("4.5.2.5", "4.5.2.6"))
            val tag = requireNotNull(fields["native_tag"])
            require(tag.matches(Regex("[A-Za-z0-9._-]+")) && tag !in setOf(".", ".."))
            val core = requireNotNull(fields["native_core_name"])
            require(core in setOf("SMAPI.dll", "StardewModdingAPI.dll"))
            return NativeReleaseSpec(hex("native_apk", 64), version, hex("native_commit", 40), tag,
                hex("native_archive_sha", 64), core, hex("native_core_sha", 64))
        }
    }

    fun verifyRelease(release: GitHubReleaseInfo) {
        require(release.tagName == tag && release.assetDigest == "sha256:$archiveSha") {
            "Fork release does not match the Android-qualified archive"
        }
        VerifiedReleaseAsset.expectedDigest(release, GitHubReleaseChecker.NATIVE_SMAPI_REPO)
    }

    fun verifyCore(directory: File) {
        val core = File(directory, coreName)
        require(core.isFile && !java.nio.file.Files.isSymbolicLink(core.toPath()))
        val sha = MessageDigest.getInstance("SHA-256")
        core.inputStream().buffered().use { input ->
            val b = ByteArray(65536)
            while (true) {
                val n = input.read(b)
                if (n < 0) break
                sha.update(b, 0, n)
            }
        }
        require(sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == coreSha) {
            "Staged SMAPI core does not match the Android-qualified binary"
        }
    }
}

/** Explicit Play action only. Fetch the exact admitted tag, never the latest arbitrary release.
 * The root module holds its kernel lock during the existing bounded archive transaction.
 * Neither the APK nor the private mod library is replaced. */
internal class NativeSmapiInstaller(private val context: Context) {
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build()

    suspend fun ensureReady(onEvent: (String, String) -> Unit): RootProfileResult = withContext(Dispatchers.IO) {
        require(!com.sdvsync.BuildConfig.CBNX_LAB) { "Native SMAPI is unavailable in the isolated lab" }
        val status = RootProfileClient().run(RootProfileAction.NATIVE_STATUS)
        if (!status.success || status.fields["native_runtime"] == "READY") return@withContext status
        require(status.fields["native_runtime"] == "UPDATE_REQUIRED")
        val spec = NativeReleaseSpec.from(status.fields)
        val repo = GitHubReleaseChecker.NATIVE_SMAPI_REPO
        val release = http.newCall(Request.Builder()
            .url("https://api.github.com/repos/$repo/releases/tags/${spec.tag}")
            .header("Accept", "application/vnd.github+json").build()).execute().use { response ->
            check(response.isSuccessful) { "Qualified native SMAPI release is unavailable" }
            val data = JSONObject(requireNotNull(response.body).string())
            require(!data.optBoolean("draft") && data.getString("tag_name") == spec.tag)
            val assets = data.getJSONArray("assets")
            val matching = (0 until assets.length()).map { assets.getJSONObject(it) }.filter {
                GitHubReleaseChecker.SMAPI_ASSET_PATTERN.matches(it.getString("name")) &&
                    it.optString("digest") == "sha256:${spec.archiveSha}"
            }
            val asset = matching.singleOrNull() ?: error("Qualified release asset is missing or ambiguous")
            GitHubReleaseInfo(spec.tag, spec.version, asset.getString("browser_download_url"),
                asset.getLong("size"), asset.getString("name"), data.optString("published_at"),
                assetDigest = asset.getString("digest"))
        }
        spec.verifyRelease(release)
        val archive = File(context.cacheDir, "cb-native-${spec.archiveSha}.zip")
        try {
            onEvent("phase", "native_downloading")
            VerifiedReleaseAsset.download(http, release, repo, archive) { done, total ->
                val percent = if (total > 0) (done.toDouble() * 100 / total).toInt().coerceIn(0, 100) else 0
                onEvent("progress", "$percent:100:native-runtime")
            }
            VerifiedReleaseAsset.verifyCached(archive, release, repo)
            val dest = CinderboxInstallationAdapter.location(InstallationLocation.LOADER)
            // The production adapter supplies the loader path; isolated lab was refused above.
            val retain = File(dest.parentFile, ".smapi-internal.native-backup-${UUID.randomUUID()}")
            onEvent("phase", "native_installing")
            val activeContext = coroutineContext
            val process = ProcessBuilder(rootProfileCommand(RootProfileAction.NATIVE_INSTALL_GUARD))
                .redirectErrorStream(true).start()
            try {
                process.inputStream.bufferedReader().use { reader ->
                    process.outputStream.bufferedWriter().use { writer ->
                        val proof = linkedMapOf<String, String>()
                        fun await(expected: String) {
                            while (true) {
                                val line = reader.readLine() ?: error("Native install guard stopped")
                                if (!line.startsWith("CB_ROOT04\t")) continue
                                val fields = line.split('\t', limit = 3)
                                if (fields.size != 3) continue
                                if (fields[1] == "error") error("Native install refused: ${fields[2]}")
                                proof[fields[1]] = fields[2]
                                if ((fields[1] == "install_guard" || fields[1] == "status") && fields[2] == expected) {
                                    check(proof["protocol"] == "1" && proof["native_protocol"] == "1")
                                    check(NativeReleaseSpec.from(proof) == spec) { "Native qualification changed" }
                                    return
                                }
                            }
                        }
                        fun exchange(command: String, expected: String) {
                            writer.write(command); writer.newLine(); writer.flush(); await(expected)
                        }
                        await("READY")
                        SmapiTransactionalInstaller.install(archive, dest,
                            checkActive = { activeContext.ensureActive() },
                            validateStage = spec::verifyCore,
                            beforePromote = { exchange("CHECK", "CHECKED") },
                            verifyPromoted = { exchange("VERIFY", "VERIFIED") },
                            retainedBackup = retain
                        )
                        exchange("FINISH", "NATIVE_INSTALLED")
                    }
                }
                check(process.waitFor() == 0) { "Native install guard failed" }
            } finally {
                // Closing the command stream releases the kernel lock on cancellation;
                // the root process does not mutate the runtime tree itself.
                runCatching { process.outputStream.close() }
            }
            RootProfileClient().run(RootProfileAction.NATIVE_STATUS).also {
                check(it.success && it.fields["native_runtime"] == "READY" &&
                    NativeReleaseSpec.from(it.fields) == spec) { "Native runtime readback failed" }
            }
        } finally {
            archive.delete()
        }
    }
}
