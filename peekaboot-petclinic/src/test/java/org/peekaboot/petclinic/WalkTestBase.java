package org.peekaboot.petclinic;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.read.ListAppender;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.WaitForSelectorState;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.extension.TestWatcher;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.web.server.LocalServerPort;

import tools.jackson.databind.JsonNode;

/**
 * A browser on the running demo and Peekaboot's verdict on what it fetched. A walk step is one {@link #visit} or
 * {@link #clickThrough}, then the checks on the page it landed on.
 */
abstract class WalkTestBase {

	/** Verdicts about speed vary with the machine, so a walk never pins them. */
	protected static final Set<String> TIMING_ISSUES = Set.of("SLOW", "VERY_SLOW", "SLOW_QUERY");

	private static final Pattern TOOLBAR_POLL = Pattern.compile(".*/peekaboot/api/traces/[0-9a-f]{32}");

	private static final Pattern TOOLBAR_POLL_URL = Pattern.compile("/peekaboot/api/traces/[0-9a-f]{32} ");

	private static final List<String> ERROR_PAGE_MARKERS = List.of("Whitelabel", "TemplateInputException",
			"TemplateProcessingException", "Exception evaluating", "??");

	private static Playwright playwright;

	private static Browser browser;

	@LocalServerPort
	protected int port;

	protected Page page;

	protected PeekabootApi api;

	protected String baseUrl;

	private BrowserContext context;

	private final List<Signal> testSignals = new CopyOnWriteArrayList<>();

	private final List<Signal> stepSignals = new CopyOnWriteArrayList<>();

	// A TestWatcher runs after @AfterEach has closed the page, hence the buffer.
	@RegisterExtension
	final TestWatcher browserSignalReport = new TestWatcher() {
		@Override
		public void testFailed(ExtensionContext extension, Throwable cause) {
			testSignals.forEach(signal -> System.out.println("[browser] " + signal));
		}
	};

	@BeforeAll
	static void launchBrowser() {
		String engine = System.getProperty("peekaboot.it.browser", "chromium");
		playwright = Playwright.create();
		BrowserType type = switch (engine) {
			case "chromium" -> playwright.chromium();
			case "firefox" -> playwright.firefox();
			case "webkit" -> playwright.webkit();
			default -> {
				playwright.close();
				throw new IllegalArgumentException(
						"peekaboot.it.browser=" + engine + " is not one of chromium, firefox, webkit");
			}
		};
		browser = type.launch(new BrowserType.LaunchOptions().setHeadless(true));
	}

	@AfterAll
	static void closeBrowser() {
		if (playwright != null) {
			playwright.close();
		}
	}

	@BeforeEach
	void openPage() {
		baseUrl = "http://localhost:" + port;
		api = new PeekabootApi(port);
		context = browser.newContext(new Browser.NewContextOptions().setLocale("en-US"));
		page = context.newPage();
		page.onConsoleMessage(message -> {
			if ("error".equals(message.type())) {
				record(new Signal("console.error", message.text(), null, 0));
			}
		});
		page.onPageError(this::recordPageError);
		page.onRequestFailed(request -> {
			// Leaving a document aborts its in-flight requests, and the events can arrive after the next step began.
			if (!isAbort(request.failure())) {
				record(new Signal("requestfailed", request.url() + " -> " + request.failure(), request.url(), 0));
			}
		});
		page.onResponse(response -> {
			if (response.status() >= 400) {
				record(new Signal("http" + response.status(), response.url(), response.url(), response.status()));
			}
		});
	}

	@AfterEach
	void closeContext() {
		if (context != null) {
			context.close();
		}
	}

	protected Response visit(String path) {
		beginStep();
		return page.navigate(baseUrl + path);
	}

	/** Clicks a link or submit button and returns the document the main frame ends on, after any redirect. */
	protected Response clickThrough(String selector) {
		beginStep();
		return page.waitForNavigation(() -> page.click(selector));
	}

	protected void beginStep() {
		stepSignals.clear();
	}

	protected void assertPageWorks(Response document, int expectedStatus) {
		assertThat(document.status()).as("status of %s", document.url()).isEqualTo(expectedStatus);
		page.waitForSelector("#peekaboot-toolbar-host",
				new Page.WaitForSelectorOptions().setState(WaitForSelectorState.ATTACHED));
		String text = (String) page.evaluate("document.body.innerText");
		assertThat(ERROR_PAGE_MARKERS).as("error-page markers in the text of %s", document.url())
			.noneMatch(text::contains);
		List<Signal> unexpected = stepSignals.stream()
			.filter(signal -> !isExpected(signal, document, expectedStatus))
			.toList();
		assertThat(unexpected).as("browser signals on %s", document.url()).isEmpty();
	}

	void recordPageError(String error) {
		if (!isAbortedToolbarPoll(error)) {
			record(new Signal("pageerror", error, null, 0));
		}
	}

	// Chromium says net::ERR_ABORTED and Firefox NS_BINDING_ABORTED.
	private static boolean isAbort(String failure) {
		return failure != null && failure.contains("ABORTED");
	}

	// WebKit reported a toolbar poll cut off by the next navigation as this page error; no failed request was seen.
	static boolean isAbortedToolbarPoll(String error) {
		return error.startsWith("Fetch API cannot load") && error.contains("due to access control checks")
				&& TOOLBAR_POLL_URL.matcher(error).find();
	}

	private static boolean isExpected(Signal signal, Response document, int expectedStatus) {
		boolean documentItself = expectedStatus >= 400 && signal.status() == expectedStatus
				&& document.url().equals(signal.url());
		// The toolbar polls its trace until it is stored, so it meets 404s meanwhile.
		boolean toolbarPoll = signal.status() == 404
				&& TOOLBAR_POLL.matcher(URI.create(signal.url()).getPath()).matches();
		// A response event already reports it, with the URL and status in hand.
		boolean resourceFailure = signal.kind().equals("console.error")
				&& signal.text().startsWith("Failed to load resource");
		return documentItself || toolbarPoll || resourceFailure;
	}

	protected static String traceIdOf(Response document) {
		return PeekabootApi.traceIdOf(document.headerValue("server-timing"))
			.orElseThrow(() -> new AssertionError("no Server-Timing trace id on " + document.url()));
	}

	protected static String traceIdOf(HttpResponse<String> answer) {
		return PeekabootApi.traceIdOf(answer.headers().firstValue("server-timing").orElse(null))
			.orElseThrow(() -> new AssertionError("no Server-Timing trace id on " + answer.uri()));
	}

	protected JsonNode assertVerdict(String traceId, String outcome, String... issueTypes) {
		JsonNode trace = api.awaitTrace(traceId);
		JsonNode summary = trace.path("summary");
		assertThat(summary.path("outcome").asString()).as("outcome in summary %s", summary).isEqualTo(outcome);
		Set<String> issues = new TreeSet<>(StreamSupport.stream(summary.path("issues").spliterator(), false)
			.map(issue -> issue.path("type").asString())
			.toList());
		issues.removeAll(TIMING_ISSUES);
		assertThat(issues).as("issue types in summary %s", summary).isEqualTo(new TreeSet<>(Set.of(issueTypes)));
		return trace;
	}

	/**
	 * The 302 of a request, found through the API: WebKit hides a redirect's headers from the page. Callers take
	 * {@code since} just before the action, so an earlier trace on the same route is not mistaken for this one.
	 */
	protected String awaitRedirectTraceId(String rootOperation, Instant since) {
		List<JsonNode> redirects = api
			.awaitListed("rootOperation=" + PeekabootApi.enc(rootOperation) + "&statusCode=302&since=" + since);
		assertThat(redirects).as("302 traces of %s since %s", rootOperation, since).hasSize(1);
		return redirects.get(0).path("traceId").asString();
	}

	protected static JsonNode issue(JsonNode trace, String type) {
		List<JsonNode> issues = StreamSupport.stream(trace.path("summary").path("issues").spliterator(), false)
			.filter(issue -> type.equals(issue.path("type").asString()))
			.toList();
		assertThat(issues).as("issues of type %s in summary %s", type, trace.path("summary")).hasSize(1);
		return issues.get(0);
	}

	/**
	 * Captures what {@code loggerClass} logs and keeps it off the console. Peekaboot's own appender joins it, or the
	 * trace would show no log.
	 */
	protected static CapturedLog captureLog(Class<?> loggerClass) {
		Logger logger = (Logger) LoggerFactory.getLogger(loggerClass);
		Appender<ILoggingEvent> peekaboot = ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME))
			.getAppender("peekaboot");
		assertThat(peekaboot).as("the root logger's peekaboot appender").isNotNull();
		return new CapturedLog(logger, peekaboot);
	}

	private void record(Signal signal) {
		testSignals.add(signal);
		stepSignals.add(signal);
	}

	private record Signal(String kind, String text, String url, int status) {

		@Override
		public String toString() {
			return kind + ": " + text;
		}

	}

	protected static final class CapturedLog implements AutoCloseable {

		private final Logger logger;

		private final Appender<ILoggingEvent> peekaboot;

		private final ListAppender<ILoggingEvent> captured = new ListAppender<>();

		private final boolean additive;

		private CapturedLog(Logger logger, Appender<ILoggingEvent> peekaboot) {
			this.logger = logger;
			this.peekaboot = peekaboot;
			this.additive = logger.isAdditive();
			captured.start();
			logger.addAppender(captured);
			logger.addAppender(peekaboot);
			logger.setAdditive(false);
		}

		List<ILoggingEvent> events() {
			return new ArrayList<>(captured.list);
		}

		@Override
		public void close() {
			logger.setAdditive(additive);
			logger.detachAppender(captured);
			logger.detachAppender(peekaboot);
		}

	}

}
