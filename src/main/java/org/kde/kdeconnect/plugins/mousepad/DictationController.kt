/*
 * SPDX-FileCopyrightText: 2026 KDE Connect contributors
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.mousepad

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.core.content.edit
import com.google.android.material.color.MaterialColors
import org.kde.kdeconnect_tp.R
import org.kde.kdeconnect_tp.databinding.ActivityMousepadBinding

/**
 * Dictation panel of Remote input: speech is recognized on the phone and shown in an editable text
 * box word by word (partial results in grey italics), and is sent to the desktop as typed text only
 * when the user presses send. The recognition language is chosen with the panel's own language
 * button, cycling through the languages set in the plugin settings (not the keyboard's language).
 *
 * Listening continues until the mic button is pressed again: Android's recognizer stops after a
 * pause, so it is restarted after every result while listening is on.
 */
class DictationController(
    private val context: Context,
    private val binding: ActivityMousepadBinding,
    private val prefs: SharedPreferences,
    private val hasMicPermission: () -> Boolean,
    private val requestMicPermission: () -> Unit,
    private val sendText: (String) -> Unit,
) {
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var languages: List<String> = emptyList()
    private var languageIndex = 0
    private var retries = 0
    private var weMutedMedia = false

    /** Start of the partial (not yet final) text in the text box; everything before it is final. */
    private var partialStart = -1

    private val text: Editable get() = binding.dictationText.text

    val isPanelVisible: Boolean get() = binding.dictationPanel.visibility == View.VISIBLE

    init {
        binding.dictationLanguage.setOnClickListener { nextLanguage() }
        binding.dictationMic.setOnClickListener { if (listening) stopListening() else startListening() }
        binding.dictationClear.setOnClickListener {
            text.clear()
            partialStart = -1
        }
        binding.dictationSend.setOnClickListener { send() }
    }

    fun applyPrefs() {
        val raw = prefs.getString(
            context.getString(R.string.mousepad_dictation_languages),
            context.getString(R.string.mousepad_dictation_languages_default),
        ) ?: ""
        languages = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { listOf(context.getString(R.string.mousepad_dictation_languages_default).substringBefore(',')) }
        languageIndex = prefs.getInt(context.getString(R.string.mousepad_dictation_language_index), 0)
            .coerceIn(0, languages.size - 1)
        updateLanguageButton()
    }

    /** The toolbar button: show the panel and start listening, or stop and hide it. */
    fun togglePanel() {
        if (isPanelVisible) {
            stopListening()
            binding.dictationPanel.visibility = View.GONE
        } else {
            binding.dictationPanel.visibility = View.VISIBLE
            startListening()
        }
    }

    /** Called when the activity pauses: the microphone must not stay on in the background. */
    fun onPause() = stopListening()

    fun onDestroy() {
        listening = false
        unmuteBeepsNow()
        recognizer?.destroy()
        recognizer = null
    }

    fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            Toast.makeText(context, R.string.mousepad_dictation_not_available, Toast.LENGTH_LONG).show()
            return
        }
        if (!hasMicPermission()) {
            requestMicPermission()
            return
        }
        listening = true
        muteBeeps()
        updateListeningState()
        listenOnce()
    }

    fun stopListening() {
        if (!listening) return
        listening = false
        recognizer?.cancel()
        commitPartial(null) // keep what was shown, as final text
        updateListeningState()
        unmuteBeepsLater()
    }

    /**
     * The recognizer plays its start/stop tones on the media stream. While dictation is listening,
     * mute media volume (if the setting is on and it is not muted already), and restore it after.
     */
    private fun muteBeeps() {
        if (weMutedMedia) return
        if (!prefs.getBoolean(context.getString(R.string.mousepad_dictation_mute_beep), true)) return
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        if (audio.isStreamMute(AudioManager.STREAM_MUSIC)) return
        try {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
            weMutedMedia = true
        } catch (e: SecurityException) {
            Log.w("DictationController", "Could not mute media volume", e)
        }
    }

    private fun unmuteBeepsLater() {
        if (!weMutedMedia) return
        // A little later, so the stop tone is muted too.
        binding.dictationMic.postDelayed({ if (!listening) unmuteBeepsNow() }, UNMUTE_DELAY_MS)
    }

    private fun unmuteBeepsNow() {
        if (!weMutedMedia) return
        weMutedMedia = false
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        try {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        } catch (e: SecurityException) {
            Log.w("DictationController", "Could not unmute media volume", e)
        }
    }

    private fun listenOnce() {
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also {
            it.setRecognitionListener(listener)
            recognizer = it
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languages[languageIndex])
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // One long session that reports each phrase as a segment, instead of stopping after
                // every pause: the recognizer beeps at every start, so restarting would beep a lot.
                putExtra(
                    RecognizerIntent.EXTRA_SEGMENTED_SESSION,
                    RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                )
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SEGMENTED_SESSION_SILENCE_MS)
            }
        }
        r.startListening(intent)
    }

    private fun nextLanguage() {
        if (languages.size < 2) return
        languageIndex = (languageIndex + 1) % languages.size
        prefs.edit { putInt(context.getString(R.string.mousepad_dictation_language_index), languageIndex) }
        updateLanguageButton()
        if (listening) {
            // Restart with the new language; text recognized so far stays.
            recognizer?.cancel()
            commitPartial(null)
            listenOnce()
        }
    }

    private fun send() {
        commitPartial(null)
        val toSend = text.toString().trim()
        if (toSend.isEmpty()) return
        sendText("$toSend ") // trailing space, so consecutive sends do not run together
        text.clear()
        partialStart = -1
        binding.dictationText.clearFocus()
    }

    private fun updateLanguageButton() {
        binding.dictationLanguage.text = languages.getOrNull(languageIndex)
            ?.substringBefore('-')?.uppercase() ?: "?"
    }

    private fun updateListeningState() {
        binding.dictationMic.alpha = if (listening) 1f else 0.6f
        binding.dictationStatus.text = if (listening) context.getString(R.string.mousepad_dictation_listening) else ""
    }

    /** Show [partial] as the not-yet-final tail of the text, in grey italics. */
    private fun showPartial(partial: String) {
        if (partialStart !in 0..text.length) partialStart = startOfNewPhrase()
        text.replace(partialStart, text.length, partial)
        val end = partialStart + partial.length
        val grey = MaterialColors.getColor(binding.dictationText, com.google.android.material.R.attr.colorOutline)
        text.setSpan(ForegroundColorSpan(grey), partialStart, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        text.setSpan(StyleSpan(Typeface.ITALIC), partialStart, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        binding.dictationText.setSelection(text.length)
    }

    /** Make the current tail final: replace it with [final] (or keep it as shown when null). */
    private fun commitPartial(final: String?) {
        if (final != null) {
            if (partialStart !in 0..text.length) partialStart = startOfNewPhrase()
            text.replace(partialStart, text.length, final)
        }
        for (span in text.getSpans(0, text.length, ForegroundColorSpan::class.java)) text.removeSpan(span)
        for (span in text.getSpans(0, text.length, StyleSpan::class.java)) text.removeSpan(span)
        partialStart = -1
        binding.dictationText.setSelection(text.length)
    }

    /** Where a new phrase starts: at the end, after a space if the text does not end in one. */
    private fun startOfNewPhrase(): Int {
        if (text.isNotEmpty() && !text.last().isWhitespace()) text.append(' ')
        return text.length
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            retries = 0
        }
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!listening || partial.isNullOrEmpty()) return
            showPartial(partial)
        }

        // Segmented session (Android 13+): each phrase arrives here, the session keeps listening.
        override fun onSegmentResults(segmentResults: Bundle) {
            val segment = segmentResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!segment.isNullOrEmpty()) commitPartial(segment) else commitPartial(null)
        }

        override fun onEndOfSegmentedSession() {
            commitPartial(null)
            if (listening) listenOnce() // only after a long silence
        }

        override fun onResults(results: Bundle?) {
            val final = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!final.isNullOrEmpty()) commitPartial(final) else commitPartial(null)
            if (listening) listenOnce() // keep listening after a pause
        }

        override fun onError(error: Int) {
            when (error) {
                // Nothing heard, or the recognizer timed out on silence: just listen again.
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    commitPartial(null)
                    if (listening) listenOnce()
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> {
                    // Usually a side effect of cancel(); retry a few times if still listening.
                    if (listening && retries < MAX_RETRIES) {
                        retries++
                        binding.dictationMic.postDelayed({ if (listening) listenOnce() }, 300)
                    }
                }
                else -> {
                    Log.w("DictationController", "Speech recognition error $error")
                    listening = false
                    commitPartial(null)
                    updateListeningState()
                    unmuteBeepsLater()
                    val msg = if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        context.getString(R.string.mousepad_dictation_no_permission)
                    } else {
                        context.getString(R.string.mousepad_dictation_error, error)
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    companion object {
        private const val MAX_RETRIES = 3
        private const val SEGMENTED_SESSION_SILENCE_MS = 120_000L
        private const val UNMUTE_DELAY_MS = 800L
    }
}
