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
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.Log
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import androidx.core.content.edit
import com.google.android.material.color.MaterialColors
import org.kde.kdeconnect_tp.R
import java.util.Locale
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
    private var sessionStartedAt = 0L
    private var sessionSegmented = false
    private var quickFailures = 0
    /** Languages whose recognizer does not keep a segmented session alive (e.g. Pixel's on-device English). */
    private val classicModeLanguages = mutableSetOf<String>()
    private val handler = Handler(Looper.getMainLooper())
    private val restartRunnable = Runnable { if (listening) listenOnce() }

    /** Start of the partial (not yet final) text in the text box; everything before it is final. */
    private var partialStart = -1

    /** Punctuation tapped while a phrase was still partial: kept after it when it becomes final. */
    private var pendingPunctuation = ""
    private var punctuationMarks: List<String> = emptyList()

    private val text: Editable get() = binding.dictationText.text

    val isPanelVisible: Boolean get() = binding.dictationPanel.visibility == View.VISIBLE

    init {
        binding.dictationLanguage.setOnClickListener { nextLanguage() }
        binding.dictationMic.setOnClickListener { if (listening) stopListening() else startListening() }
        binding.dictationClear.setOnClickListener {
            text.clear()
            partialStart = -1
            pendingPunctuation = ""
        }
        binding.dictationSend.setOnClickListener { send() }
    }

    fun applyPrefs() {
        val key = context.getString(R.string.mousepad_dictation_languages)
        // Early test builds stored "hu-HU,en-US" as the default; that now means "use the keyboard languages".
        val migratedKey = context.getString(R.string.mousepad_dictation_languages_migrated)
        if (!prefs.getBoolean(migratedKey, false)) {
            prefs.edit {
                if (prefs.getString(key, null) == "hu-HU,en-US") remove(key)
                putBoolean(migratedKey, true)
            }
        }
        val raw = prefs.getString(key, context.getString(R.string.mousepad_dictation_languages_default)) ?: ""
        languages = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { keyboardLanguages() }
            .ifEmpty { listOf(Locale.getDefault().toLanguageTag()) }
        languageIndex = prefs.getInt(context.getString(R.string.mousepad_dictation_language_index), 0)
            .coerceIn(0, languages.size - 1)
        updateLanguageButton()

        val marks = (prefs.getString(
            context.getString(R.string.mousepad_dictation_punctuation),
            context.getString(R.string.mousepad_dictation_punctuation_default),
        ) ?: "").split(' ').map { it.trim() }.filter { it.isNotEmpty() }
        if (marks != punctuationMarks) {
            punctuationMarks = marks
            buildPunctuationButtons()
        }
    }

    /**
     * The languages of the enabled keyboards (e.g. Gboard's languages), as BCP 47 tags, in order.
     * Used when no dictation languages are set, so the language button follows the keyboard setup.
     */
    private fun keyboardLanguages(): List<String> {
        val imm = context.getSystemService(InputMethodManager::class.java) ?: return emptyList()
        return imm.enabledInputMethodList.flatMap { ime ->
            imm.getEnabledInputMethodSubtypeList(ime, true)
                .filter { it.mode == "keyboard" }
                .mapNotNull { subtype ->
                    val tag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) subtype.languageTag else ""
                    @Suppress("DEPRECATION")
                    tag.ifEmpty { subtype.locale.replace('_', '-') }.ifEmpty { null }
                }
        }.distinct()
    }

    private fun buildPunctuationButtons() {
        val row = binding.dictationPunctuation
        row.removeAllViews()
        row.visibility = if (punctuationMarks.isEmpty()) View.GONE else View.VISIBLE
        val margin = (2 * context.resources.displayMetrics.density).toInt()
        for (mark in punctuationMarks) {
            val button = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            button.text = mark
            button.minWidth = 0
            button.minimumWidth = 0
            button.setPadding(0, button.paddingTop, 0, button.paddingBottom)
            button.contentDescription = context.getString(R.string.mousepad_dictation_insert, mark)
            button.setOnClickListener { insertPunctuation(mark) }
            row.addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = margin
                marginEnd = margin
            })
        }
    }

    /**
     * Insert a punctuation mark right after the previous word (no space before it; the next phrase
     * gets a space before it). While a phrase is still partial, the mark goes after that phrase.
     * Otherwise it goes at the cursor when the text box has focus, or at the end.
     */
    private fun insertPunctuation(mark: String) {
        if (listening && partialStart in 0..text.length) {
            pendingPunctuation += mark
            text.append(mark)
            binding.dictationText.setSelection(text.length)
            return
        }
        val pos = if (binding.dictationText.hasFocus()) binding.dictationText.selectionEnd.coerceIn(0, text.length) else text.length
        var start = pos
        while (start > 0 && text[start - 1] == ' ') start--
        text.replace(start, pos, mark)
        binding.dictationText.setSelection(start + mark.length)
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
        handler.removeCallbacks(restartRunnable)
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
        updateListeningState()
        listenOnce()
    }

    fun stopListening() {
        if (!listening) return
        listening = false
        handler.removeCallbacks(restartRunnable)
        recognizer?.cancel()
        commitPartial(null) // keep what was shown, as final text
        updateListeningState()
    }

    private fun listenOnce() {
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also {
            it.setRecognitionListener(listener)
            recognizer = it
        }
        val language = languages[languageIndex]
        sessionSegmented = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && language !in classicModeLanguages
        sessionStartedAt = SystemClock.elapsedRealtime()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            if (sessionSegmented && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // One long session that reports each phrase as a segment, instead of stopping after
                // every pause: the recognizer beeps at every start, so restarting would beep a lot.
                putExtra(
                    RecognizerIntent.EXTRA_SEGMENTED_SESSION,
                    RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                )
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SEGMENTED_SESSION_SILENCE_MS)
                // Let the speaker pause to think without the phrase being closed (a hint; the recognizer may ignore it).
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, PHRASE_PAUSE_MS)
            }
        }
        r.startListening(intent)
    }

    private fun restartAfter(delayMs: Long) {
        handler.removeCallbacks(restartRunnable)
        if (listening) handler.postDelayed(restartRunnable, delayMs)
    }

    private fun nextLanguage() {
        if (languages.size < 2) return
        languageIndex = (languageIndex + 1) % languages.size
        prefs.edit { putInt(context.getString(R.string.mousepad_dictation_language_index), languageIndex) }
        updateLanguageButton()
        if (listening) {
            // Restart with the new language; text recognized so far stays. A fresh recognizer, a bit
            // later: right after cancel() the microphone is still busy (ERROR_AUDIO otherwise).
            handler.removeCallbacks(restartRunnable)
            recognizer?.destroy()
            recognizer = null
            commitPartial(null)
            quickFailures = 0
            restartAfter(SWITCH_DELAY_MS)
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
        text.replace(partialStart, text.length, partial + pendingPunctuation)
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
            text.replace(partialStart, text.length, final + pendingPunctuation)
        }
        pendingPunctuation = ""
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
            restartAfter(0) // only after a long silence
        }

        override fun onResults(results: Bundle?) {
            val final = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!final.isNullOrEmpty()) commitPartial(final) else commitPartial(null)
            quickFailures = 0
            restartAfter(0) // keep listening after a pause
        }

        override fun onError(error: Int) {
            when (error) {
                // Nothing heard, or the recognizer timed out on silence: just listen again.
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    commitPartial(null)
                    val quick = SystemClock.elapsedRealtime() - sessionStartedAt < QUICK_FAILURE_MS
                    if (quick) {
                        // A session that ends at once would restart (and beep) in a loop. If a segmented
                        // session keeps doing that, use the classic mode for this language instead.
                        quickFailures++
                        if (sessionSegmented && quickFailures >= QUICK_FAILURES_BEFORE_FALLBACK) {
                            Log.i("DictationController", "Segmented session not kept alive for ${languages[languageIndex]}, using classic mode")
                            classicModeLanguages += languages[languageIndex]
                            quickFailures = 0
                        }
                        restartAfter(QUICK_FAILURE_BACKOFF_MS)
                    } else {
                        quickFailures = 0
                        restartAfter(0)
                    }
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_AUDIO -> {
                    // Usually a side effect of cancel() or of a language switch (microphone still
                    // busy); retry a few times if still listening.
                    if (listening && retries < MAX_RETRIES) {
                        retries++
                        restartAfter(SWITCH_DELAY_MS)
                    } else if (listening) {
                        listening = false
                        updateListeningState()
                        Toast.makeText(context, context.getString(R.string.mousepad_dictation_error, error), Toast.LENGTH_LONG).show()
                    }
                }
                else -> {
                    Log.w("DictationController", "Speech recognition error $error")
                    listening = false
                    commitPartial(null)
                    updateListeningState()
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
        private const val SEGMENTED_SESSION_SILENCE_MS = 10_000 // must be an Int extra; Google caps it at 10 s
        private const val SWITCH_DELAY_MS = 400L
        private const val QUICK_FAILURE_MS = 1_500L
        private const val QUICK_FAILURES_BEFORE_FALLBACK = 3
        private const val QUICK_FAILURE_BACKOFF_MS = 600L
        private const val PHRASE_PAUSE_MS = 6_000
    }
}
