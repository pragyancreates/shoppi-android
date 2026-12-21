package com.shoppi.app.benchmark

import android.os.Bundle
import android.util.Log
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.shoppi.app.BuildConfig
import com.shoppi.app.di.processAppGraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.time.LocalDate

/** Shell-only entry point for out-of-trace fixture preparation, absent from production APKs. */
class BenchmarkFixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val status = TextView(this).apply { text = "Preparing benchmark fixture" }
        setContentView(status)
        lifecycleScope.launch {
            try {
                val summary = withTimeout(120_000) {
                    withContext(Dispatchers.IO) {
                        check(packageName == "com.shoppi.app.benchmark")
                        check(BuildConfig.SUPABASE_URL.isEmpty() && BuildConfig.SUPABASE_ANON_KEY.isEmpty())
                        val fixture = BenchmarkFixture.valueOf(requireNotNull(intent.getStringExtra("fixture")))
                        val anchor = LocalDate.parse(requireNotNull(intent.getStringExtra("anchor")))
                        val graph = processAppGraph(applicationContext).init(allowFirstInstall = true)
                        check(!graph.isCloudConfigured())
                        fixture.prepare(graph, anchor).also {
                            check(getSharedPreferences("benchmark", MODE_PRIVATE).edit()
                                .putBoolean("denyAnalytics", fixture == BenchmarkFixture.ANALYTICS_OFF)
                                .commit())
                        }
                    }
                }
                status.text = "Benchmark fixture ready: $summary"
            } catch (e: TimeoutCancellationException) {
                status.text = "Benchmark fixture failed: exceeded 120 s"
                Log.e("ShoppiBenchmark", "Fixture preparation timed out", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status.text = "Benchmark fixture failed: ${e.message}"
                Log.e("ShoppiBenchmark", "Fixture preparation failed", e)
            }
        }
    }
}
