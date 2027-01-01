package dev.awgproxy.app

import android.app.job.JobScheduler
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class UpdatesTest {
    private fun release(version: String) = JSONObject("""
        {"tag_name":"v$version","assets":[{"name":"WgTunnel-$version.apk","size":1024,
        "browser_download_url":"https://github.com/${BuildConfig.REPOSITORY}/releases/download/v$version/WgTunnel-$version.apk"}]}
    """)

    @Test fun versionOrdering() {
        assertEquals(BuildConfig.VERSION_CODE, Updates.versionCode(BuildConfig.VERSION_NAME))
        assertEquals("1.10.0", Updates.parse(release("1.10.0"), Updates.versionCode("1.9.9"))?.version)
        assertNull(Updates.parse(release("1.0.0"), Updates.versionCode("1.0.0")))
        assertNull(Updates.parse(release("0.9.0"), Updates.versionCode("1.0.0")))
    }

    @Test fun rejectUnexpectedSources() {
        val json = release("1.2.3")
        json.getJSONArray("assets").getJSONObject(0).put("browser_download_url", "https://example.org/app.apk")
        assertThrows(NoSuchElementException::class.java) { Updates.parse(json, 1) }
        assertThrows(IllegalArgumentException::class.java) { Updates.parse(release("1.2.3").put("draft", true), 1) }
    }

    @Test fun periodicJob() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val original = Updates.automatic(context)
        try {
            Updates.setAutomatic(context, true)
            val job = checkNotNull(scheduler.getPendingJob(Updates.JOB))
            assertTrue(job.isPeriodic && job.isPersisted)
            assertEquals(TimeUnit.HOURS.toMillis(3), job.intervalMillis)
            Updates.setAutomatic(context, false)
            assertFalse(Updates.automatic(context))
            Updates.start(context)
            assertNull(scheduler.getPendingJob(Updates.JOB))
        } finally {
            Updates.setAutomatic(context, original)
        }
    }
}
