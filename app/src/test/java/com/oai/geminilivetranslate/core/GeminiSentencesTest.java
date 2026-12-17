package com.oai.geminilivetranslate.core;

import com.oai.geminilivetranslate.core.GeminiSentences.Span;
import org.junit.Test;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;

public class GeminiSentencesTest {
    private static void check(boolean result) {
        if (!result) throw new AssertionError();
    }

    @Test public void followsOnlyModelPunctuation() {
        List<Span> result = GeminiSentences.align("Xin chào, bạn khỏe không? Tốt!", Arrays.asList(
                new Span("Xin", 0, 120), new Span("chào", 200, 500),
                new Span("bạn", 4700, 5100), new Span("khỏe", 5200, 5500),
                new Span("không", 5600, 6000), new Span("Tốt!", 8000, 8500)));
        check(result.size() == 2);
        check(result.get(0).text.equals("Xin chào, bạn khỏe không?"));
        check(result.get(0).startMs == 0 && result.get(0).endMs == 6000);
        check(result.get(1).text.equals("Tốt!") && result.get(1).startMs == 8000);
    }

    @Test public void longSentenceNeverSplit() {
        List<Span> words = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            if (i > 0) text.append(" ");
            text.append("một");
            words.add(new Span("một", i * 1000, i * 1000 + 300));
        }
        text.append(".");
        List<Span> result = GeminiSentences.align(text.toString(), words);
        check(result.size() == 1 && result.get(0).endMs == 39300);
        check(result.get(0).text.equals(text.toString()));
    }

    @Test public void missingDataNeverCreatesOrGuessesCues() {
        Span first = new Span("Một", 0, 100);
        Span second = new Span("Hai", 500, 750);
        check(GeminiSentences.align("Một Hai", Arrays.asList(first, second)).isEmpty());
        check(GeminiSentences.align("Một. Hai", Arrays.asList(first, second)).isEmpty());
        check(GeminiSentences.align("Một. Hai.", Arrays.asList(first)).isEmpty());
        check(GeminiSentences.align("Một. Hai.", Arrays.asList(first, new Span("Hai", -1, 750))).isEmpty());
        check(GeminiSentences.align("Một.", Arrays.asList(new Span("Một", 0, 0))).isEmpty());
        check(GeminiSentences.align("Hai. Một.", Arrays.asList(second, first)).isEmpty());
        check(GeminiSentences.align("Một.", new ArrayList<>()).isEmpty());
    }

    @Test public void preservesQuotesAndAdjacentSentences() {
        List<Span> result = GeminiSentences.align("“Đúng!” 再见。好？", Arrays.asList(
                new Span("Đúng", 0, 110), new Span("再见", 200, 300), new Span("好", 350, 700)));
        check(result.size() == 3);
        check(result.get(0).text.equals("“Đúng!”"));
        check(result.get(1).text.equals("再见。"));
        check(result.get(2).text.equals("好？"));
    }
}
