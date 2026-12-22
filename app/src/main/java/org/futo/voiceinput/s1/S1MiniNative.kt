package org.futo.voiceinput.s1

internal object S1MiniNative {
    init {
        System.loadLibrary("s1mini")
    }

    /** Returns [cleanedText, nativeMetricsJson]. All text crosses JNI as UTF-8 bytes. */
    external fun normalize(
        nativeLibraryDir: String,
        modelPath: String,
        prompt: ByteArray,
        contextSize: Int,
        maxNewTokens: Int,
        threads: Int,
        runtime: String
    ): Array<ByteArray>

    external fun cancel()
    external fun unload()
    external fun availableBackends(nativeLibraryDir: String): Array<ByteArray>
}
