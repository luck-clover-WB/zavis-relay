// ZAVIS Relay · 2026-12-29 · AGPL-3.0
package com.mcnaveen.watchrelay.update

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.mcnaveen.watchrelay.BuildConfig
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.toByteString

class RelayUpdateProvider : FileProvider()

internal sealed interface UpdateStatus {
    data object Idle : UpdateStatus
    data object Checking : UpdateStatus
    data object Current : UpdateStatus
    data class New(val release: Release) : UpdateStatus
    data class Downloading(val percent: Int) : UpdateStatus
    data class Ready(val release: Release) : UpdateStatus
    data class Failure(val reason: String) : UpdateStatus
}

internal class RelayUpdates(private val app: Context) {
    private val prefs = app.getSharedPreferences("relay_updates", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val current = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    val status = current.asStateFlow()
    private val enabled = MutableStateFlow(prefs.getBoolean("launch_check", false))
    val launchCheck = enabled.asStateFlow()
    private val directory get() = File(app.cacheDir, "verified-relay-updates")
    private fun apk(release: Release) = File(directory, release.filename)

    fun setLaunchCheck(on: Boolean) {
        enabled.value = on
        prefs.edit().putBoolean("launch_check", on).apply()
        if (on) checkIfDue()
    }

    // Only on foreground entry, opt-in and no more often than once a day.
    fun checkIfDue() {
        val age = System.currentTimeMillis() - prefs.getLong("last_check", 0L)
        if (enabled.value && age !in 0 until TimeUnit.DAYS.toMillis(1) &&
            (current.value == UpdateStatus.Idle || current.value == UpdateStatus.Current ||
                current.value is UpdateStatus.Failure)) checkLatest()
    }

    fun checkLatest() {
        if (current.value is UpdateStatus.Downloading || current.value == UpdateStatus.Checking) return
        current.value = UpdateStatus.Checking
        prefs.edit().putLong("last_check", System.currentTimeMillis()).apply()
        scope.launch {
            current.value = guarded {
                val release = ReleaseFeed.latest(BuildConfig.VERSION_CODE.toLong())
                if (release == null) {
                    deleteOldDownloads()
                    UpdateStatus.Current
                } else {
                    val file = apk(release)
                    deleteOldDownloads(except = file)
                    if (file.isFile && runCatching { verify(file, release) }.isSuccess) {
                        UpdateStatus.Ready(release)
                    } else {
                        file.delete()
                        UpdateStatus.New(release)
                    }
                }
            }
        }
    }

    fun download() {
        val release = (current.value as? UpdateStatus.New)?.release ?: return
        current.value = UpdateStatus.Downloading(0)
        scope.launch {
            current.value = guarded {
                val pending = File.createTempFile("relay-", ".apk", app.cacheDir)
                try {
                    ReleaseFeed.download(release, pending) { current.value = UpdateStatus.Downloading(it) }
                    verify(pending, release)
                    if (!directory.isDirectory && !directory.mkdirs()) throw IOException()
                    val file = apk(release)
                    if (!pending.renameTo(file)) throw IOException()
                    deleteOldDownloads(except = file)
                    UpdateStatus.Ready(release)
                } finally {
                    pending.delete()
                }
            }
        }
    }

    private fun deleteOldDownloads(except: File? = null) {
        directory.listFiles()?.filter {
            it != except && it.isFile && it.name.startsWith("ZAVIS-Relay-") && it.extension == "apk"
        }?.forEach { it.delete() }
    }

    private suspend fun guarded(task: () -> UpdateStatus): UpdateStatus = withContext(Dispatchers.IO) {
        try {
            task()
        } catch (error: UpdateFailure) {
            UpdateStatus.Failure(error.message ?: "배포 파일 확인 실패")
        } catch (_: IOException) {
            UpdateStatus.Failure("네트워크와 저장 공간을 확인한 뒤 다시 시도하세요.")
        } catch (_: Exception) {
            UpdateStatus.Failure("배포 파일을 확인하지 못했습니다. GitHub에서 버전을 확인하세요.")
        }
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.identity(): ApkIdentity {
        val signers = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
        val code = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()
        val ids = signers.orEmpty().map { it.toByteArray().toByteString().sha256().hex() }.toSet()
        return ApkIdentity(packageName, code, versionName, ids, applicationInfo?.minSdkVersion ?: 0)
    }

    @Suppress("DEPRECATION")
    private fun verify(file: File, release: Release) {
        if (!file.isFile || file.length() != release.bytes) throw UpdateFailure("파일이 없습니다. 다시 다운로드하세요.")
        file.inputStream().use { ReleaseFeed.copyChecked(it, null, release) }
        val pm = app.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val installed = pm.getPackageInfo(app.packageName, flags)
        val candidate = pm.getPackageArchiveInfo(file.absolutePath, flags)
            ?: throw UpdateFailure("Android 설치 파일을 읽을 수 없습니다.")
        validateUpgrade(installed.identity(), candidate.identity(), release, Build.VERSION.SDK_INT)
    }

    // Invoked only from a visible button. Grant access solely to the explicit APK URI.
    fun requestPermission(context: Context) {
        try {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")))
        } catch (_: Exception) {
            current.value = UpdateStatus.Failure("기기 설정에서 이 앱의 설치 권한을 확인하거나 GitHub를 이용하세요.")
        }
    }

    suspend fun install(context: Context) {
        val ready = current.value as? UpdateStatus.Ready ?: return
        if (!app.packageManager.canRequestPackageInstalls()) {
            requestPermission(context)
            return
        }
        val file = apk(ready.release)
        val verified = guarded {
            verify(file, ready.release)
            ready
        }
        if (current.value != ready) return
        if (verified is UpdateStatus.Failure) {
            file.delete()
            current.value = verified
            return
        }
        try {
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.updates", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                clipData = ClipData.newRawUri("ZAVIS Relay", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            current.value = UpdateStatus.Failure("설치 화면을 열 수 없습니다. GitHub에서 APK를 다운로드하세요.")
        }
    }
}
