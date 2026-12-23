package org.peekaboot.backend.mapper.trace;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.stacktrace.StackTraceFolding.FoldedTrace;
import org.peekaboot.backend.stacktrace.StackTraceFolding.Range;
import org.peekaboot.backend.stacktrace.StackTraceRules;

/**
 * A captured stack trace as the wire carries it, for a log and a failed span alike. Masked whole
 * before folding, so a secret spanning lines (a PEM key) still matches and the ranges index the
 * masked lines. {@link #forOneRow} gives the form that folds each distinct text once.
 */
final class WireStackTraces {

    record WireStackTrace(@Nullable String text, List<Range> hiddenFrames, List<Range> applicationFrames) {
        static final WireStackTrace NONE = new WireStackTrace(null, List.of(), List.of());
    }

    private final MaskingEngine maskingEngine;
    private final StackTraceRules stackTraceRules;
    private final @Nullable Map<String, WireStackTrace> memo;

    WireStackTraces(MaskingEngine maskingEngine, StackTraceRules stackTraceRules) {
        this(maskingEngine, stackTraceRules, null);
    }

    private WireStackTraces(
            MaskingEngine maskingEngine, StackTraceRules stackTraceRules, @Nullable Map<String, WireStackTrace> memo) {
        this.maskingEngine = maskingEngine;
        this.stackTraceRules = stackTraceRules;
        this.memo = memo;
    }

    /**
     * A form that keeps each distinct text's result for its own lifetime. It is for one trace row,
     * whose spans and logs repeat one trace; keyed by the text itself, so two texts never share an entry.
     * The memo is a plain HashMap, so the instance must stay on one thread.
     */
    WireStackTraces forOneRow() {
        return new WireStackTraces(maskingEngine, stackTraceRules, new HashMap<>());
    }

    WireStackTrace of(@Nullable String captured) {
        if (captured == null) {
            return WireStackTrace.NONE;
        }
        if (memo == null) {
            return fold(captured);
        }
        WireStackTrace known = memo.get(captured);
        if (known == null) {
            known = fold(captured);
            memo.put(captured, known);
        }
        return known;
    }

    private WireStackTrace fold(String captured) {
        FoldedTrace folded = stackTraceRules.fold(maskingEngine.maskValue(captured));
        // The ranges index into folded.lines(), not the raw captured string: String.lines() splits
        // on a lone \r where the browser's split('\n') would not, so sending anything else back
        // would leave the two disagreeing about which line a given index names.
        return new WireStackTrace(String.join("\n", folded.lines()), folded.hidden(), folded.applicationFrames());
    }
}
