package com.kafkasl.phonewhisper

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneBackupTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    init { PhoneBackup.isFree = { false } }
    private val dir = File(ctx.filesDir, "models/${PhoneBackup.MODEL.archive}")

    @After fun tearDown() { File(ctx.filesDir, "models").deleteRecursively() }

    @Test fun `the backup's real file names are recognised`() {
        dir.mkdirs()
        for (name in listOf("model.int8.onnx", "tokens.txt")) File(dir, name).writeText("x")
        assertTrue(LocalTranscriber.detectModelConfig(dir)!!.modelConfig.nemo.model.endsWith("model.int8.onnx"))
    }

    @Test fun `the backup from before still works`() {
        dir.mkdirs()
        for (name in listOf("encoder_model.ort", "decoder_model_merged.ort", "tokens.txt")) File(dir, name).writeText("x")
        val moonshine = LocalTranscriber.detectModelConfig(dir)!!.modelConfig.moonshine
        assertTrue(moonshine.encoder.endsWith("encoder_model.ort"))
        assertTrue(moonshine.mergedDecoder.endsWith("decoder_model_merged.ort"))
    }

    @Test fun `after a limit the phone takes over only once the backup is there`() {
        PhoneBackup.googleHitLimit()
        assertFalse(PhoneBackup.shouldUseNow(ctx))
        dir.mkdirs()
        assertTrue(PhoneBackup.shouldUseNow(ctx))
    }

    @Test fun `limits and lost connections offer the backup but a bad key does not`() {
        assertEquals(Problem.Fix.BACKUP, Problem.explain("You exceeded your current quota").fix)
        assertEquals(Problem.Fix.BACKUP, Problem.explain("Unable to resolve host \"generativelanguage.googleapis.com\"").fix)
        assertEquals(Problem.Fix.KEY, Problem.explain("API key not valid").fix)
        assertTrue(Problem.isLimit("HTTP 429 Too Many Requests"))
        assertFalse(Problem.isLimit("timeout"))
    }
}
