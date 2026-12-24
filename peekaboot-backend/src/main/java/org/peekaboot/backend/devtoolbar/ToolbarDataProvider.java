package org.peekaboot.backend.devtoolbar;

import java.util.List;
import org.peekaboot.backend.config.PeekabootJson;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import tools.jackson.core.SerializableString;
import tools.jackson.core.io.CharacterEscapes;
import tools.jackson.core.io.SerializedString;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.databind.ObjectWriter;

/** The JSON blob {@link ToolbarShell} embeds in the page for toolbar.js to read before it calls home. */
public class ToolbarDataProvider {

    /**
     * The blob sits verbatim inside a script element, so beyond JSON's own escapes
     * {@code <} and {@code >} are written as the unicode escapes {@code ScriptSafeEscapes}
     * holds: a literal {@code </script>} in a request path would otherwise end the element
     * and inject markup.
     *
     * <p>Everything beyond ASCII is escaped too. The filter encodes the blob with the page's
     * charset, which may lack the character, and a script element decodes no character
     * reference.
     */
    private static final ObjectWriter WRITER =
            PeekabootJson.MAPPER.writer().with(new ScriptSafeEscapes()).with(JsonWriteFeature.ESCAPE_NON_ASCII);

    private final PeekabootTracingProperties tracingProperties;
    private final MaskingEngine maskingEngine;
    private final boolean sqlStudio;

    /** @param sqlStudio whether the application serves SQL Studio, which the overlay then links a query to */
    public ToolbarDataProvider(
            PeekabootTracingProperties tracingProperties, MaskingEngine maskingEngine, boolean sqlStudio) {
        this.tracingProperties = tracingProperties;
        this.maskingEngine = maskingEngine;
        this.sqlStudio = sqlStudio;
    }

    /**
     * The effective thresholds, the mask literal and whether SQL Studio is served, under the names
     * {@code /api/features} publishes them: the bar never fetches that endpoint, and the overlay it
     * opens colours, highlights and links by these.
     */
    record ToolbarFeatures(
            long slowSpanThresholdMs,
            long verySlowSpanThresholdMs,
            long slowQueryThresholdMs,
            String maskLiteral,
            boolean sqlStudio) {}

    /** What toolbar.js shows for the request the page came from. */
    record ToolbarSummary(
            String method, String path, int status, String traceId, String basePath, ToolbarFeatures features) {}

    /**
     * The page came from outside a traced request; the bar waits for the next one, skipping the
     * calls under {@code ignoredPathPrefixes}.
     */
    record IdleMode(boolean idle, String basePath, List<String> ignoredPathPrefixes, ToolbarFeatures features) {}

    /**
     * What the bar shows for a page that came out of a traced request.
     *
     * @param basePath where the browser reaches Peekaboot from this page: the {@code /peekaboot}
     *     prefix behind the request's context path
     */
    public String getToolbarSummaryJson(String basePath, String method, String path, int status, String traceId) {
        return WRITER.writeValueAsString(
                new ToolbarSummary(method, maskingEngine.maskValue(path), status, traceId, basePath, features()));
    }

    /**
     * What the bar shows on Swagger UI, which has no request of its own.
     *
     * @param ignoredPathPrefixes the paths, as the browser addresses them, whose calls the bar does not report
     */
    public String getIdleModeJson(String basePath, List<String> ignoredPathPrefixes) {
        return WRITER.writeValueAsString(new IdleMode(true, basePath, ignoredPathPrefixes, features()));
    }

    private ToolbarFeatures features() {
        return new ToolbarFeatures(
                tracingProperties.getSlowSpanThreshold().toMillis(),
                tracingProperties.getVerySlowSpanThreshold().toMillis(),
                tracingProperties.getSlowQueryThreshold().toMillis(),
                MaskingEngine.MASK_LITERAL,
                sqlStudio);
    }

    private static final class ScriptSafeEscapes extends CharacterEscapes {

        private static final long serialVersionUID = 1L;

        private static final int[] ASCII_ESCAPES = standardAsciiEscapesForJSON();
        private static final SerializedString LESS_THAN = new SerializedString("\\u003c");
        private static final SerializedString GREATER_THAN = new SerializedString("\\u003e");

        static {
            ASCII_ESCAPES['<'] = ESCAPE_CUSTOM;
            ASCII_ESCAPES['>'] = ESCAPE_CUSTOM;
        }

        @Override
        public int[] getEscapeCodesForAscii() {
            return ASCII_ESCAPES;
        }

        @Override
        public SerializableString getEscapeSequence(int ch) {
            return switch (ch) {
                case '<' -> LESS_THAN;
                case '>' -> GREATER_THAN;
                default -> null;
            };
        }
    }
}
