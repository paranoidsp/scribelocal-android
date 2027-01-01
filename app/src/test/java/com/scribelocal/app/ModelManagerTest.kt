package com.scribelocal.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.scribelocal.app.data.models.ModelCatalog
import com.scribelocal.app.data.models.ModelManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModelManagerTest {

    private lateinit var manager: ModelManager

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "models").deleteRecursively()
        manager = ModelManager(context)
    }

    private fun installFakeModel(modelId: String, vararg fileNames: String) {
        val dir = manager.modelDir(modelId).apply { mkdirs() }
        for (name in fileNames) {
            File(dir, name).writeText("dummy")
        }
        File(dir, ".ready").writeText("ok")
        manager.refreshAllStates()
    }

    @Test
    fun resolveMoonshineFilesDistinguishesCachedAndUncachedDecoders() {
        installFakeModel(
            "moonshine-base-en-int8",
            "preprocess.onnx",
            "encode.int8.onnx",
            "uncached_decode.int8.onnx",
            "cached_decode.int8.onnx",
            "tokens.txt"
        )

        val resolved = manager.resolveMoonshineFiles("moonshine-base-en-int8")
        assertNotNull(resolved)
        assertEquals("preprocess.onnx", File(resolved!!.preprocessor).name)
        assertEquals("encode.int8.onnx", File(resolved.encoder).name)
        assertEquals("uncached_decode.int8.onnx", File(resolved.uncachedDecoder).name)
        assertEquals("cached_decode.int8.onnx", File(resolved.cachedDecoder).name)
        assertNotEquals(resolved.uncachedDecoder, resolved.cachedDecoder)
        assertEquals("tokens.txt", File(resolved.tokens).name)
    }

    @Test
    fun resolveTransducerWhisperVadAndDiarizationModels() {
        installFakeModel(
            ModelCatalog.DEFAULT_ASR_MODEL_ID,
            "encoder.int8.onnx",
            "decoder.int8.onnx",
            "joiner.int8.onnx",
            "tokens.txt"
        )
        val para = manager.resolveTransducerFiles(ModelCatalog.DEFAULT_ASR_MODEL_ID)
        assertNotNull(para)
        assertEquals("encoder.int8.onnx", File(para!!.encoder).name)
        assertEquals("decoder.int8.onnx", File(para.decoder).name)
        assertEquals("joiner.int8.onnx", File(para.joiner).name)

        installFakeModel(
            "whisper-small",
            "small-encoder.int8.onnx",
            "small-decoder.int8.onnx",
            "small-tokens.txt"
        )
        val whisper = manager.resolveWhisperFiles("whisper-small")
        assertNotNull(whisper)
        assertEquals("small-encoder.int8.onnx", File(whisper!!.encoder).name)
        assertEquals("small-decoder.int8.onnx", File(whisper.decoder).name)

        assertFalse(manager.isDiarizationReady())
        installFakeModel(ModelCatalog.VAD_MODEL_ID, "silero_vad.onnx")
        installFakeModel(ModelCatalog.DIARIZATION_SEG_MODEL_ID, "model.int8.onnx")
        installFakeModel(ModelCatalog.DIARIZATION_EMB_MODEL_ID, "3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx")

        assertNotNull(manager.resolveVadModelPath())
        assertTrue(manager.isDiarizationReady())
        assertNotNull(manager.resolveDiarizationSegmentationPath())
        assertNotNull(manager.resolveDiarizationEmbeddingPath())
    }

    @Test
    fun memoryTierAndRecommendedModelsAdaptToRamAndLanguage() {
        val gb = 1024L * 1024L * 1024L
        assertEquals(ModelCatalog.DeviceMemoryTier.LOW, ModelCatalog.classifyMemoryTier(4L * gb))
        assertEquals(ModelCatalog.DeviceMemoryTier.STANDARD, ModelCatalog.classifyMemoryTier(8L * gb))
        assertEquals(ModelCatalog.DeviceMemoryTier.HIGH, ModelCatalog.classifyMemoryTier(12L * gb))

        // English on Standard/High RAM: Moonshine fast live + Parakeet v2 polish
        val enStd = ModelCatalog.recommendedModelIdsForLanguage("en", ModelCatalog.DeviceMemoryTier.STANDARD)
        assertTrue(enStd.contains("moonshine-base-en-int8"))
        assertTrue(enStd.contains(ModelCatalog.DEFAULT_ASR_MODEL_ID))
        assertEquals(ModelCatalog.DEFAULT_ASR_MODEL_ID, ModelCatalog.defaultActiveModelIdForLanguage("en", ModelCatalog.DeviceMemoryTier.STANDARD))

        // English on Low RAM (<6 GB): Moonshine only (avoids OOM)
        val enLow = ModelCatalog.recommendedModelIdsForLanguage("en", ModelCatalog.DeviceMemoryTier.LOW)
        assertTrue(enLow.contains("moonshine-base-en-int8"))
        assertFalse(enLow.contains(ModelCatalog.DEFAULT_ASR_MODEL_ID))
        assertEquals("moonshine-base-en-int8", ModelCatalog.defaultActiveModelIdForLanguage("en", ModelCatalog.DeviceMemoryTier.LOW))

        // Hindi on High RAM (12 GB+): Whisper Base live + Whisper Large-v3 Turbo polish
        val hiHigh = ModelCatalog.recommendedModelIdsForLanguage("hi", ModelCatalog.DeviceMemoryTier.HIGH)
        assertTrue(hiHigh.contains("whisper-base"))
        assertTrue(hiHigh.contains("whisper-large-v3-turbo"))
        assertEquals("whisper-large-v3-turbo", ModelCatalog.defaultActiveModelIdForLanguage("hi", ModelCatalog.DeviceMemoryTier.HIGH))

        // Hindi on Standard RAM (8 GB): Whisper Base live + Whisper Small polish
        assertEquals("whisper-small", ModelCatalog.defaultActiveModelIdForLanguage("hi", ModelCatalog.DeviceMemoryTier.STANDARD))

        // Hindi on Low RAM (4 GB): Whisper Base
        assertEquals("whisper-base", ModelCatalog.defaultActiveModelIdForLanguage("hi", ModelCatalog.DeviceMemoryTier.LOW))
    }
}
