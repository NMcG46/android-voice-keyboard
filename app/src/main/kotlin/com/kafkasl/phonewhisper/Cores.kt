package com.kafkasl.phonewhisper

import java.io.File

/**
 * How many processor cores to use for speech on the phone. Every core gets an equal share of the work, so one
 * slow core makes all the fast ones wait. The Galaxy S23+ has five fast cores and three slow ones, and many
 * cheaper phones have only two fast ones.
 */
object Cores {
    /** More than this gives little extra speed for much more heat. */
    private const val MOST = 4

    val fast: Int by lazy { fastOf(read()) }

    /** Cores at least half as strong as the strongest. With nothing known, or all alike, up to [MOST]. */
    internal fun fastOf(strengths: List<Int>): Int {
        val best = strengths.maxOrNull() ?: return MOST
        return strengths.count { it * 2 >= best }.coerceIn(2, MOST)
    }

    /** Android's own measure of each core, or its top clock speed on phones that don't give one. */
    private fun read(): List<Int> {
        fun each(file: String) = (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { n ->
            try { File("/sys/devices/system/cpu/cpu$n/$file").readText().trim().toIntOrNull() } catch (_: Exception) { null }
        }
        return each("cpu_capacity").ifEmpty { each("cpufreq/cpuinfo_max_freq") }
    }
}
