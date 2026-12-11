/*
 * Copyright (c) 2019 Hemanth Savarala.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by
 * the Free Software Foundation either version 3 of the License, or (at your
 * option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR
 * A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 */

package code.name.monkey.retromusic.lyrics

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * The speech model lives outside the APK. It is downloaded from the settings, on the user's own
 * initiative; nothing checks for it over the network while lyrics are generated.
 */
class SpeechModel(private val context: Context) {

    private val directory get() = File(context.filesDir, "sherpa/sensevoice")
    val modelFile get() = File(directory, MODEL.name)
    val tokensFile get() = File(directory, TOKENS.name)

    /** Compared by length only: hashing 237 MB before every use would take too long. */
    val isReady get() = modelFile.length() == MODEL.bytes && tokensFile.length() == TOKENS.bytes

    /** Host of a Hugging Face mirror; [REPOSITORY] is appended to it. */
    var source: String
        get() = PreferenceManager.getDefaultSharedPreferences(context)
            .getString(SOURCE, DEFAULT_SOURCE)?.trim()?.trimEnd('/')
            ?.ifEmpty { DEFAULT_SOURCE } ?: DEFAULT_SOURCE
        set(value) {
            PreferenceManager.getDefaultSharedPreferences(context).edit {
                putString(SOURCE, value.trim().trimEnd('/'))
            }
        }

    /**
     * Emits the number of bytes fetched so far, out of [TOTAL_BYTES], and completes once both
     * files are verified and in place. An interrupted download resumes from what was fetched.
     */
    fun download(): Flow<Long> = flow {
        val client = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
        directory.mkdirs()
        var finishedBytes = 0L
        for (file in FILES) {
            val part = File(directory, file.name + ".part")
            val request = Request.Builder()
                .url("$source/$REPOSITORY/resolve/main/${file.name}")
                .apply {
                    if (part.length() in 1 until file.bytes) {
                        header("Range", "bytes=${part.length()}-")
                    }
                }
                .build()
            var written = 0L
            // A dropped connection or a cancel keeps the partial file for the range header above.
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    part.delete()
                    throw IOException("HTTP ${response.code}")
                }
                val resume = response.code == 206
                written = if (resume) part.length() else 0L
                val input = response.body?.byteStream() ?: throw IOException("Empty body")
                FileOutputStream(part, resume).use { output ->
                    val buffer = ByteArray(1 shl 16)
                    var reported = written
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (written - reported >= REPORT_STEP_BYTES) {
                            reported = written
                            emit(finishedBytes + written)
                        }
                    }
                }
            }
            finishedBytes += file.bytes
            emit(finishedBytes)
            if (part.length() != file.bytes || part.sha256() != file.sha256) {
                part.delete()
                throw IOException("${file.name} is damaged")
            }
            part.renameTo(File(directory, file.name))
        }
    }.flowOn(Dispatchers.IO)

    private fun File.sha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private class RemoteFile(val name: String, val bytes: Long, val sha256: String)

    companion object {
        /** Key of the download source in the default preferences. */
        const val SOURCE = "speech_model_source"
        const val DEFAULT_SOURCE = "https://hf-mirror.com"
        /** Fragment result key the download and the source dialog report back on. */
        const val RESULT = "speech_model_result"
        private const val REPOSITORY = "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09"
        private const val REPORT_STEP_BYTES = 512L shl 10

        private val MODEL = RemoteFile(
            "model.int8.onnx", 237_115_547,
            "12ca1a2ae7ecf3e0019ef2822307ee0b5cadc9196569e379b4c4026f8205276d",
        )
        private val TOKENS = RemoteFile(
            "tokens.txt", 315_894,
            "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc",
        )
        private val FILES = listOf(MODEL, TOKENS)

        /** Everything [download] has to fetch. */
        val TOTAL_BYTES = FILES.sumOf { it.bytes }
    }
}
