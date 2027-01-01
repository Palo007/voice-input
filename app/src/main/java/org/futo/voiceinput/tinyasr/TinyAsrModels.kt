package org.futo.voiceinput.tinyasr

import org.futo.voiceinput.recognition.PackedDownload
import org.futo.voiceinput.recognition.PerformanceClass
import org.futo.voiceinput.recognition.RecognitionModel
import org.futo.voiceinput.recognition.RecognitionModelArtifact
import org.futo.voiceinput.recognition.TranscriptionBehavior

/** TinyASR by Telegram. A recording is recognized in one language, so each language is its own model. */
object TinyAsrModels {
    const val SLOVAK_RUNTIME = "tinyasr_sk"
    const val ENGLISH_RUNTIME = "tinyasr_en"
    val RUNTIMES = setOf(SLOVAK_RUNTIME, ENGLISH_RUNTIME)
    internal const val VOICE_DETECTOR = "silero_vad.onnx"
    private const val REVISION = "e536ec4abc61625b162a37275b9bdb6b23c1cc5d"
    private const val PAGE = "https://huggingface.co/TelegramMessenger/TinyASR"

    private val voiceDetector = artifact(VOICE_DETECTOR,
        2_204_103, "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31",
        1_936_861, "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13")

    val slovak = model(
        runtimeId = SLOVAK_RUNTIME, language = "Slovak", directoryName = "tinyasr-pl-cs-sk",
        description = "Shows Slovak text as you speak. A very small model from Telegram that needs little storage and memory, " +
            "and looks out for the names in your dictionary. It understands only Slovak; for other languages, including English, " +
            "use another model.",
        speech = artifact("pl-cs-sk.tzf",
            39_697_123, "85fe86f3c4dd21c290d8e564def1b3c0b45c92590a39f17baf3205d16189ca84",
            31_813_763, "66ecf9a7b787e9dc77e8b1eb56357e38f309101ea8c531825b34961f8da891fd")
    )

    val english = model(
        runtimeId = ENGLISH_RUNTIME, language = "English", directoryName = "tinyasr-en-ru-uk",
        description = "Shows English text as you speak. A very small model from Telegram that needs little storage and memory, " +
            "and looks out for the names in your dictionary. Larger English models make fewer mistakes.",
        speech = artifact("en-ru-uk.tzf",
            38_257_705, "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69",
            33_400_935, "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53")
    )

    val models = listOf(slovak, english)

    internal fun languageCode(model: RecognitionModel) = if (model == slovak) "sk" else "en"

    private fun model(
        runtimeId: String, language: String, directoryName: String, description: String, speech: RecognitionModelArtifact
    ) = RecognitionModel(
        id = runtimeId.replace('_', '-'),
        version = REVISION,
        runtimeId = runtimeId,
        variantId = null,
        directoryName = directoryName,
        source = "Telegram TinyASR, with the Silero voice detector",
        licenseAttribution = "Apache 2.0 (TinyASR), MIT (Silero VAD)",
        displayName = "TinyASR $language",
        description = description,
        transcription = TranscriptionBehavior.LIVE,
        recognitionLanguages = language,
        performanceClass = PerformanceClass.LIGHT,
        infoUrl = PAGE,
        artifacts = listOf(speech, voiceDetector)
    )

    /** The publisher offers only gzip files. */
    private fun artifact(name: String, sizeBytes: Long, sha256: String, packedBytes: Long, packedSha256: String) =
        RecognitionModelArtifact(name, "$PAGE/resolve/$REVISION/models/$name.gz?download=true", sizeBytes, sha256,
            PackedDownload(packedBytes, packedSha256))
}
