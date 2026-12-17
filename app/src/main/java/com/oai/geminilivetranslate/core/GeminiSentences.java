package com.oai.geminilivetranslate.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/** Only explicit sentence endings in Gemini's text can close a timed caption. */
public final class GeminiSentences {
    private GeminiSentences() {}

    public static final class Span {
        public final String text;
        public final long startMs;
        public final long endMs;

        public Span(String text, long startMs, long endMs) {
            this.text = text;
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    private static final Pattern END = Pattern.compile("[.!?…。！？؟।॥]+[\"'”’»）)\\]」』]*$");
    private static final Pattern SEPARATOR = Pattern.compile("[\\p{P}\\p{Z}\\s]*");

    /** Match in response order, never searching past an unaccounted word. */
    public static List<Span> align(String text, List<Span> words) {
        if (words.isEmpty()) return Collections.emptyList();
        List<Span> sentences = new ArrayList<>();
        int cursor = 0;
        int previousWord = 0;
        int sentenceStart = 0;
        long startMs = -1;
        long lastStart = -1;
        long lastEnd = -1;
        for (Span word : words) {
            if (word.text.isEmpty() || word.startMs < 0 || word.endMs <= word.startMs ||
                    word.startMs < lastStart || word.endMs < lastEnd) {
                return Collections.emptyList();
            }
            int from = cursor;
            while (!text.startsWith(word.text, from)) {
                if (from >= text.length() || !SEPARATOR.matcher(text).region(from, from + 1).matches()) {
                    return Collections.emptyList();
                }
                from++;
            }
            // Punctuation may belong to the preceding annotation or only to content.text.
            int boundary = from;
            while (boundary > cursor && Character.isWhitespace(text.charAt(boundary - 1))) boundary--;
            while (boundary > cursor && "“‘«（([「『".indexOf(text.charAt(boundary - 1)) >= 0) boundary--;
            if (startMs >= 0 && !SEPARATOR.matcher(word.text).matches() &&
                    END.matcher(text).region(previousWord, boundary).find()) {
                String sentence = text.substring(sentenceStart, boundary).trim();
                sentences.add(new Span(sentence, startMs, lastEnd));
                sentenceStart = boundary;
                startMs = -1;
            }
            if (startMs < 0) startMs = word.startMs;
            previousWord = from;
            cursor = from + word.text.length();
            lastStart = word.startMs;
            lastEnd = word.endMs;
        }
        if (!SEPARATOR.matcher(text).region(cursor, text.length()).matches()) return Collections.emptyList();
        String tail = text.substring(sentenceStart).trim();
        // No implicit closing cue at EOF and no partial SRT if the mapping is incomplete.
        if (!END.matcher(tail).find()) return Collections.emptyList();
        sentences.add(new Span(tail, startMs, lastEnd));
        return sentences;
    }
}
