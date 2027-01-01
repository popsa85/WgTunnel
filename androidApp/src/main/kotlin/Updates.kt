package dev.awgproxy.app

import android.app.job.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal data class Release(val version: String, val url: String, val size: Long, val digest: String?)
internal data class UpdateState(
    val release: Release? = null,
    val busy: Boolean = false,
    val message: String = "",
    val file: File? = null
)

internal object Updates {
    const val JOB = 3107
    private const val REPO = BuildConfig.REPOSITORY
    private const val LIMIT = 150L * 1024 * 1024
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val state = MutableStateFlow(UpdateState())

    private fun preferences(context: Context) =
        context.getSharedPreferences("updates", Context.MODE_PRIVATE)

    fun automatic(context: Context) = preferences(context).getBoolean("automatic", true)

    fun setAutomatic(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean("automatic", enabled).apply()
        start(context)
    }

    fun start(context: Context) {
        val app = context.applicationContext
        val scheduler = app.getSystemService(JobScheduler::class.java)
        if (!automatic(app)) {
            scheduler.cancel(JOB)
            return
        }
        if (scheduler.getPendingJob(JOB) == null) {
            scheduler.schedule(JobInfo.Builder(JOB, ComponentName(app, UpdateJob::class.java))
                .setPeriodic(TimeUnit.HOURS.toMillis(3))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true).build())
        }
        checkNow()
    }

    fun checkNow() { scope.launch { checkRelease() } }

    internal fun versionCode(version: String): Int {
        require(version.matches(Regex("""(0|[1-9]\d{0,2})(\.(0|[1-9]\d{0,2})){2}""")))
        return version.split('.').fold(0) { n, part -> n * 1000 + part.toInt() }
    }

    internal fun parse(json: JSONObject, installed: Int): Release? {
        require(!json.optBoolean("draft") && !json.optBoolean("prerelease"))
        val tag = json.getString("tag_name")
        val version = tag.removePrefix("v")
        if (versionCode(version) <= installed) return null
        val name = "WgTunnel-$version.apk"
        val url = "https://github.com/$REPO/releases/download/$tag/$name"
        val assets = json.getJSONArray("assets")
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.single {
            it.getString("name") == name && it.getString("browser_download_url") == url
        }
        val size = apk.getLong("size")
        require(size in 1..LIMIT)
        val digest = if (apk.isNull("digest")) null else apk.getString("digest")
        require(digest == null || digest.matches(Regex("sha256:[a-f0-9]{64}")))
        return Release(version, url, size, digest)
    }

    private fun connection(url: String): HttpURLConnection {
        val uri = URL(url)
        require(uri.protocol == "https" && uri.host in setOf("api.github.com", "github.com",
            "release-assets.githubusercontent.com", "objects.githubusercontent.com"))
        return (uri.openConnection() as HttpURLConnection).apply {
            connectTimeout = 12000
            readTimeout = 30000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", "WgTunnel/${BuildConfig.VERSION_NAME}")
        }
    }

    suspend fun checkRelease() = withContext(Dispatchers.IO) {
        if (!lock.tryLock()) return@withContext
        val previous = state.value
        state.value = previous.copy(busy = true, message = "Проверка…")
        try {
            val api = connection("https://api.github.com/repos/$REPO/releases/latest")
            try {
                when (api.responseCode) {
                    404 -> state.value = UpdateState(message = "Нет опубликованных релизов")
                    200 -> {
                        val json = api.inputStream.bufferedReader().use { JSONObject(it.readText()) }
                        val release = parse(json, BuildConfig.VERSION_CODE)
                        val file = previous.file?.takeIf { previous.release == release && it.isFile }
                        state.value = UpdateState(release, file = file, message = if (release == null)
                            "Установлена последняя версия" else "Доступна версия ${release.version}")
                    }
                    else -> throw IOException()
                }
            } finally { api.disconnect() }
        } catch (e: CancellationException) {
            state.value = previous
            throw e
        } catch (_: Exception) {
            state.value = previous.copy(message = "Не удалось проверить обновления")
        } finally { lock.unlock() }
    }

    fun download(context: Context) {
        val app = context.applicationContext
        scope.launch {
            if (!lock.tryLock()) return@launch
            val previous = state.value
            val part = File(app.cacheDir, "updates/download.part")
            try {
                val release = previous.release ?: return@launch
                state.value = previous.copy(busy = true, message = "Загрузка…")
                part.parentFile?.mkdirs()
                fetch(release, part)
                verify(app, part, release)
                val target = File(part.parentFile, "WgTunnel.apk")
                check(part.renameTo(target))
                state.value = UpdateState(release, message = "Версия ${release.version} проверена", file = target)
            } catch (_: Exception) {
                state.value = previous.copy(message = "Ошибка загрузки или проверки APK. Установка отменена", file = null)
            } finally {
                part.delete()
                lock.unlock()
            }
        }
    }

    private fun fetch(release: Release, file: File) {
        var url = release.url
        repeat(5) {
            val http = connection(url)
            try {
                if (http.responseCode in listOf(301,302,303,307,308)) {
                    url = URL(http.url, http.getHeaderField("Location")).toString()
                    return@repeat
                }
                check(http.responseCode == 200)
                val digest = MessageDigest.getInstance("SHA-256")
                var count = 0L
                http.inputStream.use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(65536)
                        var last = -1L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            count += n
                            check(count <= release.size)
                            digest.update(buffer, 0, n)
                            output.write(buffer, 0, n)
                            val percent = count * 100 / release.size
                            if (percent != last) {
                                state.value = state.value.copy(message = "Загрузка · $percent%")
                                last = percent
                            }
                        }
                    }
                }
                check(count == release.size)
                release.digest?.let { expected ->
                    check("sha256:" + digest.digest().joinToString("") { "%02x".format(it) } == expected)
                }
                return
            } finally { http.disconnect() }
        }
        throw IOException()
    }

    @Suppress("DEPRECATION")
    private fun verify(context: Context, apk: File, release: Release) {
        val pm = context.packageManager
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        val candidate = checkNotNull(pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES))
        check(candidate.packageName == installed.packageName && candidate.versionName == release.version)
        check(PackageInfoCompat.getLongVersionCode(candidate) == versionCode(release.version).toLong())
        check(PackageInfoCompat.getLongVersionCode(candidate) > PackageInfoCompat.getLongVersionCode(installed))
        val trusted = checkNotNull(installed.signatures).toSet()
        check(trusted.isNotEmpty() && trusted == candidate.signatures?.toSet())
    }

    fun install(context: Context) {
        val file = state.value.file ?: return
        if (!file.isFile) {
            state.value = state.value.copy(file = null, message = "Скачайте APK повторно")
            return
        }
        try {
            if (!context.packageManager.canRequestPackageInstalls()) {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")))
                state.value = state.value.copy(message = "Разрешите установку и нажмите «Установить» ещё раз")
                return
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            state.value = state.value.copy(message = "Не удалось открыть установщик Android")
        }
    }
}

class UpdateJob : JobService() {
    private var work: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        if (!Updates.automatic(this)) return false
        work = CoroutineScope(Dispatchers.Main).launch {
            Updates.checkRelease()
            jobFinished(params, false)
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return false
    }
}
