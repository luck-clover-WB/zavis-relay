// ZAVIS Relay · 2026-12-29 · AGPL-3.0
package com.mcnaveen.watchrelay.update

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal class UpdateFailure(message: String) : IOException(message)

internal data class Release(val version: String, val code: Long, val bytes: Long, val sha256: String) {
    val filename get() = "ZAVIS-Relay-$version.apk"
    val url get() = "${ReleaseFeed.PROJECT}/releases/download/v$version/$filename"
}

/** A release must match this fork's public, stable GitHub channel and versionCode scheme. */
internal object ReleaseFeed {
    private const val REPO = "luck-clover-WB/zavis-relay"
    const val PROJECT = "https://github.com/$REPO"
    const val WEBSITE = "$PROJECT/releases/latest"
    const val API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val MAX_METADATA = 1024 * 1024
    private const val MAX_APK = 64L * 1024 * 1024
    private val stableTag = Regex("""v(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)""")
    private val checksum = Regex("""sha256:[0-9a-f]{64}""")

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .callTimeout(90, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).build()
    }

    fun parse(json: JSONObject, installed: Long): Release? {
        if (json.getBoolean("draft") || json.getBoolean("prerelease")) {
            throw UpdateFailure("정식 버전이 아닙니다.")
        }
        val tag = json.getString("tag_name")
        val parts = stableTag.matchEntire(tag)?.groupValues ?: throw UpdateFailure("버전 형식을 확인할 수 없습니다.")
        val code = parts[1].toLong() * 10000 + parts[2].toLong() * 100 + parts[3].toLong()
        if (code <= installed) return null
        val version = tag.drop(1)
        val assets = json.getJSONArray("assets")
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.singleOrNull {
            it.optString("name") == "ZAVIS-Relay-$version.apk"
        } ?: throw UpdateFailure("이 버전의 설치 파일을 찾을 수 없습니다.")
        val digest = apk.optString("digest")
        val size = apk.optLong("size", -1L)
        if (apk.optString("state") != "uploaded" || !checksum.matches(digest) || size !in 1..MAX_APK) {
            throw UpdateFailure("설치 파일의 크기 또는 검사값이 올바르지 않습니다.")
        }
        val release = Release(version, code, size, digest.removePrefix("sha256:"))
        if (apk.optString("browser_download_url") != release.url) throw UpdateFailure("배포 주소가 일치하지 않습니다.")
        return release
    }

    fun latest(installed: Long): Release? {
        val request = Request.Builder().url(API)
            .header("User-Agent", "ZAVIS-Relay")
            .header("Accept", "application/vnd.github+json")
            .header("Cache-Control", "no-cache").build()
        return client.newCall(request).execute().use { response ->
            checkResponse(response)
            val data = ByteArrayOutputStream()
            response.body!!.byteStream().use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    if (data.size() + n > MAX_METADATA) throw UpdateFailure("배포 정보가 너무 큽니다.")
                    data.write(buf, 0, n)
                }
            }
            parse(JSONObject(data.toString("UTF-8")), installed)
        }
    }

    private fun checkResponse(response: Response) {
        when (response.code) {
            200 -> Unit
            403, 429 -> throw UpdateFailure("GitHub 요청이 제한됐습니다. 잠시 후 다시 시도하세요.")
            404 -> throw UpdateFailure("공개된 배포 파일을 찾지 못했습니다.")
            else -> throw UpdateFailure("GitHub 응답 오류 (${response.code})")
        }
    }

    // Follow GitHub's signed, temporary asset URL only. No cookies or credentials.
    fun redirect(from: HttpUrl, target: String): HttpUrl {
        val next = from.resolve(target) ?: throw UpdateFailure("잘못된 다운로드 주소입니다.")
        val permitted = next.host == "release-assets.githubusercontent.com" ||
            next.host == "objects.githubusercontent.com" || next.host == "github-releases.githubusercontent.com"
        if (!permitted || !next.isHttps || next.port != 443 || next.username.isNotEmpty() ||
            next.password.isNotEmpty() || next.fragment != null) throw UpdateFailure("공식 배포 주소를 확인할 수 없습니다.")
        return next
    }

    fun download(release: Release, output: File, progress: (Int) -> Unit) {
        var url = release.url.toHttpUrl()
        for (step in 0..3) {
            val request = Request.Builder().url(url).header("User-Agent", "ZAVIS-Relay")
                .header("Accept-Encoding", "identity").build()
            client.newCall(request).execute().use { response ->
                if (response.isRedirect) {
                    url = redirect(url, response.header("Location").orEmpty())
                } else {
                    checkResponse(response)
                    val body = response.body ?: throw UpdateFailure("빈 설치 파일입니다.")
                    if (body.contentLength() >= 0 && body.contentLength() != release.bytes) {
                        throw UpdateFailure("설치 파일의 크기가 다릅니다.")
                    }
                    body.byteStream().use { input ->
                        output.outputStream().use { dest -> copyChecked(input, dest, release, progress) }
                    }
                    return
                }
            }
        }
        throw UpdateFailure("다운로드 주소를 확인할 수 없습니다.")
    }

    fun copyChecked(input: InputStream, output: OutputStream?, release: Release, progress: (Int) -> Unit = {}) {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32768)
        var total = 0L
        var last = 0
        while (true) {
            val n = input.read(buffer)
            if (n == -1) break
            total += n
            if (total > release.bytes) throw UpdateFailure("설치 파일 크기가 일치하지 않습니다.")
            hash.update(buffer, 0, n)
            output?.write(buffer, 0, n)
            val percent = (total * 100 / release.bytes).toInt()
            if (percent != last) progress(percent)
            last = percent
        }
        if (total != release.bytes || hash.digest().toByteString().hex() != release.sha256) {
            throw UpdateFailure("설치 파일 검증에 실패했습니다. 다시 확인해 주세요.")
        }
    }
}

internal data class ApkIdentity(
    val packageName: String, val versionCode: Long, val versionName: String?,
    val certificates: Set<String>, val minSdk: Int
)

internal fun validateUpgrade(current: ApkIdentity, incoming: ApkIdentity, release: Release, sdk: Int) {
    if (incoming.packageName != current.packageName || incoming.versionCode <= current.versionCode ||
        incoming.versionCode != release.code || incoming.versionName != release.version) {
        throw UpdateFailure("다른 앱이거나 올바른 업데이트 버전이 아닙니다.")
    }
    if (current.certificates.isEmpty() || current.certificates != incoming.certificates) {
        throw UpdateFailure("현재 앱과 서명이 달라 설치를 중단했습니다.")
    }
    if (incoming.minSdk > sdk) throw UpdateFailure("이 버전에는 더 최신 Android가 필요합니다.")
}
