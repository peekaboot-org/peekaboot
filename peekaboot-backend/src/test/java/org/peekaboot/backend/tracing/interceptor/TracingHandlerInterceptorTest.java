package org.peekaboot.backend.tracing.interceptor;

import static io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.common.KeyValue;
import io.micrometer.common.KeyValues;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.tck.TestObservationRegistry;
import jakarta.servlet.DispatcherType;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.peekaboot.backend.tracing.tags.StaticResourceMarker;
import org.peekaboot.backend.tracing.tags.ValidationTags;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.web.filter.ServerHttpObservationFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.resource.ResourceHttpRequestHandler;
import org.springframework.web.servlet.view.RedirectView;

class TracingHandlerInterceptorTest {

    private TestObservationRegistry observationRegistry;
    private TracingHandlerInterceptor interceptor;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    /**
     * The names of the observations that were stopped, in stop order. The registry's own
     * assertions say whether each observation stopped but not in which order, and a nested
     * dispatch has to end both dispatches' spans in a fixed sequence.
     */
    private final List<String> stoppedObservations = new ArrayList<>();

    /** The handler span's high-cardinality tags as they stood when it stopped, the last moment a tag still reaches the span. */
    private final List<KeyValues> handlerTagsAtStop = new ArrayList<>();

    @BeforeEach
    void setUp() {
        observationRegistry = TestObservationRegistry.create();
        observationRegistry.observationConfig().observationHandler(new ObservationHandler<>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }

            @Override
            public void onStop(Observation.Context context) {
                stoppedObservations.add(context.getName());
                if ("spring.handler".equals(context.getName())) {
                    handlerTagsAtStop.add(context.getHighCardinalityKeyValues());
                }
            }
        });
        interceptor = new TracingHandlerInterceptor(observationRegistry);
        request = new MockHttpServletRequest();
        response = new MockHttpServletResponse();
    }

    @AfterEach
    void closeLeakedScopes() {
        // tests that call preHandle without a matching completion leave the
        // thread-local scope open; drain it so tests stay isolated
        Observation.Scope scope;
        while ((scope = observationRegistry.getCurrentObservationScope()) != null) {
            scope.close();
        }
    }

    @Test
    void preHandleStartsHandlerObservation() {
        request.setRequestURI("/api/users");
        Object handler = new Object();

        interceptor.preHandle(request, response, handler);

        assertThat(observationRegistry)
                .hasObservationWithNameEqualTo("spring.handler")
                .that()
                .hasLowCardinalityKeyValue("handler.type", "Object");
    }

    @Test
    void postHandleStopsHandlerAndStartsViewObservation() {
        request.setRequestURI("/api/users");
        Object handler = new Object();
        ModelAndView modelAndView = new ModelAndView("users/list");

        interceptor.preHandle(request, response, handler);
        interceptor.postHandle(request, response, handler, modelAndView);

        assertThat(observationRegistry)
                .hasNumberOfObservationsWithNameEqualTo("spring.handler", 1)
                .hasNumberOfObservationsWithNameEqualTo("spring.view.render", 1);

        assertThat(observationRegistry)
                .hasObservationWithNameEqualTo("spring.view.render")
                .that()
                .hasHighCardinalityKeyValue("view.name", "users/list")
                .hasContextualNameEqualTo("users/list");
    }

    /** A handler may return a View instance rather than a name; it renders all the same. */
    @Test
    void postHandleStartsViewObservationForAViewInstance() {
        request.setRequestURI("/api/users");
        Object handler = new Object();
        ModelAndView modelAndView = new ModelAndView(new RedirectView("/users"));

        interceptor.preHandle(request, response, handler);
        interceptor.postHandle(request, response, handler, modelAndView);

        assertThat(observationRegistry)
                .hasObservationWithNameEqualTo("spring.view.render")
                .that()
                .hasHighCardinalityKeyValue("view.name", "RedirectView");
    }

    @Test
    void postHandleDoesNotStartViewObservationWhenNoView() {
        request.setRequestURI("/api/users");
        Object handler = new Object();

        interceptor.preHandle(request, response, handler);
        interceptor.postHandle(request, response, handler, null);

        assertThat(observationRegistry)
                .hasNumberOfObservationsWithNameEqualTo("spring.handler", 1)
                .hasNumberOfObservationsWithNameEqualTo("spring.view.render", 0);
    }

    @Test
    void afterCompletionStopsViewObservation() {
        request.setRequestURI("/api/users");
        Object handler = new Object();
        ModelAndView modelAndView = new ModelAndView("users/list");

        interceptor.preHandle(request, response, handler);
        interceptor.postHandle(request, response, handler, modelAndView);
        interceptor.afterCompletion(request, response, handler, null);

        assertThat(observationRegistry)
                .hasNumberOfObservationsWithNameEqualTo("spring.handler", 1)
                .hasNumberOfObservationsWithNameEqualTo("spring.view.render", 1);
        assertThat(observationRegistry)
                .hasObservationWithNameEqualTo("spring.view.render")
                .that()
                .hasBeenStopped();
    }

    /** A template that throws mid-render fails after postHandle opened the view span; the error lands on that span. */
    @Test
    void afterCompletionRecordsAViewRenderingExceptionOnTheViewObservation() {
        request.setRequestURI("/api/users");
        Object handler = new Object();
        RuntimeException exception = new RuntimeException("template blew up");

        interceptor.preHandle(request, response, handler);
        interceptor.postHandle(request, response, handler, new ModelAndView("users/list"));
        interceptor.afterCompletion(request, response, handler, exception);

        assertThat(observationRegistry)
                .hasObservationWithNameEqualTo("spring.view.render")
                .that()
                .hasError(exception)
                .hasBeenStopped();
        assertThat(observationRegistry)
                .hasObservationWithNameEqualTo("spring.handler")
                .that()
                .doesNotHaveError()
                .hasBeenStopped();
        assertThat(observationRegistry.getCurrentObservation()).isNull();
    }

    /** postHandle is skipped when the handler throws; afterCompletion records the error and still stops the observation. */
    @Test
    void afterCompletionRecordsTheHandlerExceptionAndStopsTheObservation() {
        request.setRequestURI("/api/users");
        Object handler = new Object();
        RuntimeException exception = new RuntimeException("Handler error");

        interceptor.preHandle(request, response, handler);
        interceptor.afterCompletion(request, response, handler, exception);

        assertThat(observationRegistry)
                .hasObservationWithNameEqualTo("spring.handler")
                .that()
                .hasError(exception)
                .hasBeenStopped();
    }

    /** A resolver that answers the handler's exception hands afterCompletion none; the handler span still fails with it. */
    @Test
    void afterCompletionRecordsAFailureAResolverAnsweredOnTheHandlerObservation() {
        Object handler = new Object();
        IllegalStateException failure = new IllegalStateException("answered by a resolver");

        interceptor.preHandle(request, response, handler);
        TracingHandlerInterceptor.failHandler(request, failure);
        interceptor.afterCompletion(request, response, handler, null);

        assertThat(observationRegistry)
                .hasObservationWithNameEqualTo("spring.handler")
                .that()
                .hasError(failure)
                .hasBeenStopped();
    }

    /** The error page can render where Peekaboot's tracing is off, so no interceptor ran. */
    @Test
    void failHandlerIsANoOpWhereTheInterceptorNeverRan() {
        TracingHandlerInterceptor.failHandler(request, new IllegalStateException("answered by a resolver"));

        assertThat(request.getAttributeNames().hasMoreElements()).isFalse();
    }

    /** A forwarded handler's failure is its own dispatch's; the forwarding dispatch's spans stay OK. */
    @Test
    void failHandlerFailsOnlyTheInnermostDispatchsHandler() {
        List<Throwable> handlerErrors = new ArrayList<>();
        observationRegistry.observationConfig().observationHandler(new ObservationHandler<>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }

            @Override
            public void onStop(Observation.Context context) {
                if ("spring.handler".equals(context.getName())) {
                    handlerErrors.add(context.getError());
                }
            }
        });
        Object outerHandler = new Object();
        Object forwardedHandler = new Object();
        IllegalStateException failure = new IllegalStateException("answered by a resolver");

        interceptor.preHandle(request, response, outerHandler);
        interceptor.postHandle(request, response, outerHandler, new ModelAndView("forward:/users"));
        request.setDispatcherType(DispatcherType.FORWARD);
        interceptor.preHandle(request, response, forwardedHandler);
        TracingHandlerInterceptor.failHandler(request, failure);
        interceptor.afterCompletion(request, response, forwardedHandler, null);
        request.setDispatcherType(DispatcherType.REQUEST);
        interceptor.afterCompletion(request, response, outerHandler, null);

        assertThat(handlerErrors)
                .as("outer handler first, then the forwarded one")
                .containsExactly(null, failure);
        assertThat(observationRegistry)
                .hasObservationWithNameEqualTo("spring.view.render")
                .that()
                .doesNotHaveError();
    }

    /** The handler span ended when the handler handed off, so an async failure leaves it OK, as without a resolver. */
    @Test
    void failHandlerOnTheAsyncRedispatchLeavesTheEndedHandlerSpanAlone() {
        Object handler = new Object();

        interceptor.preHandle(request, response, handler);
        interceptor.afterConcurrentHandlingStarted(request, response, handler);
        request.setDispatcherType(DispatcherType.ASYNC);
        interceptor.preHandle(request, response, handler);
        TracingHandlerInterceptor.failHandler(request, new IllegalStateException("answered by a resolver"));
        interceptor.afterCompletion(request, response, handler, null);

        assertThat(observationRegistry).hasNumberOfObservationsWithNameEqualTo("spring.handler", 1);
        assertThat(observationRegistry)
                .hasObservationWithNameEqualTo("spring.handler")
                .that()
                .doesNotHaveError()
                .hasBeenStopped();
    }

    @Test
    void preHandleResolvesHandlerMethodName() throws NoSuchMethodException {
        request.setRequestURI("/api/users");
        HandlerMethod handlerMethod =
                new HandlerMethod(new TestController(), TestController.class.getMethod("getUsers"));

        interceptor.preHandle(request, response, handlerMethod);

        assertThat(observationRegistry)
                .hasObservationWithNameEqualTo("spring.handler")
                .that()
                .hasHighCardinalityKeyValue("handler.name", "TestController.getUsers")
                .hasContextualNameEqualTo("TestController.getUsers");
    }

    @Test
    void preHandleMarksAResourceHandlerRequestOnTheServerObservation() {
        ServerRequestObservationContext server = serverObservation();

        interceptor.preHandle(request, response, new ResourceHttpRequestHandler());

        assertThat(server.getHighCardinalityKeyValue(StaticResourceMarker.TAG_KEY))
                .isEqualTo(KeyValue.of(StaticResourceMarker.TAG_KEY, "true"));
        assertThat(observationRegistry)
                .as("the handler span still starts; the export judges the request once its status is known")
                .hasObservationWithNameEqualTo("spring.handler");
    }

    /** The server observation is the controller's, whose own work a static file it forwards to or includes must not drop. */
    @ParameterizedTest
    @EnumSource(
            value = DispatcherType.class,
            names = {"FORWARD", "INCLUDE"})
    void preHandleLeavesAStaticFileANestedDispatchServesUnmarked(DispatcherType nested) {
        ServerRequestObservationContext server = serverObservation();
        request.setDispatcherType(nested);

        interceptor.preHandle(request, response, new ResourceHttpRequestHandler());

        assertThat(server.getHighCardinalityKeyValue(StaticResourceMarker.TAG_KEY))
                .isNull();
    }

    @Test
    void preHandleLeavesAControllerRequestUnmarked() throws NoSuchMethodException {
        ServerRequestObservationContext server = serverObservation();
        HandlerMethod handlerMethod =
                new HandlerMethod(new TestController(), TestController.class.getMethod("getUsers"));

        interceptor.preHandle(request, response, handlerMethod);

        assertThat(server.getHighCardinalityKeyValue(StaticResourceMarker.TAG_KEY))
                .isNull();
    }

    @Test
    void preHandleOpensScopeSoChildObservationsNestUnderHandler() {
        request.setRequestURI("/api/users");
        Object handler = new Object();

        interceptor.preHandle(request, response, handler);

        assertThat(observationRegistry.getCurrentObservation())
                .as("handler observation should be current while the handler executes")
                .isNotNull();
        assertThat(observationRegistry.getCurrentObservation().getContext().getName())
                .isEqualTo("spring.handler");

        interceptor.postHandle(request, response, handler, null);

        assertThat(observationRegistry.getCurrentObservation())
                .as("scope should be closed after postHandle")
                .isNull();
    }

    /** A form the handler answered without throwing: the span names what failed, never what the visitor typed. */
    @Test
    void postHandleTagsTheHandlerWithItsFailedBindings() {
        Object handler = new Object();
        BeanPropertyBindingResult bindings =
                new BeanPropertyBindingResult(new FixtureForm("pk-rejected-42", ""), "fixtureForm");
        bindings.rejectValue("nickname", "Size", "too long");
        bindings.rejectValue("city", "NotBlank", "must not be blank");
        ModelAndView modelAndView = new ModelAndView("form", bindings.getModel());

        interceptor.preHandle(request, response, handler);
        interceptor.postHandle(request, response, handler, modelAndView);

        assertThat(handlerTagsAtStop).singleElement().satisfies(tags -> {
            assertThat(tags)
                    .contains(
                            KeyValue.of(ValidationTags.OBJECTS, "fixtureForm"),
                            KeyValue.of(ValidationTags.ERROR_COUNT, "2"),
                            KeyValue.of(ValidationTags.FIELDS, "city,nickname"),
                            KeyValue.of(ValidationTags.CODES, "NotBlank,Size"));
            assertThat(tags)
                    .extracting(KeyValue::getValue)
                    .noneMatch(value -> value.contains("pk-rejected-42") || value.contains("too long"));
        });
    }

    /** Every failed binding on the handler goes into one set of tags, a global error adding a code but no field. */
    @Test
    void postHandleTagsEveryFailedBindingOnTheHandlerOnce() {
        Object handler = new Object();
        BeanPropertyBindingResult owner = new BeanPropertyBindingResult(new FixtureForm("pk-rejected-42", ""), "owner");
        owner.rejectValue("nickname", "Size", "too long");
        owner.rejectValue("city", "NotBlank", "must not be blank");
        BeanPropertyBindingResult address = new BeanPropertyBindingResult(new FixtureForm("ok", "Berlin"), "address");
        address.reject("Mismatch", "does not match");
        ModelAndView modelAndView = new ModelAndView("form");
        modelAndView.addAllObjects(owner.getModel());
        modelAndView.addAllObjects(address.getModel());

        interceptor.preHandle(request, response, handler);
        interceptor.postHandle(request, response, handler, modelAndView);

        assertThat(handlerTagsAtStop)
                .singleElement()
                .satisfies(tags -> assertThat(tags)
                        .contains(
                                KeyValue.of(ValidationTags.OBJECTS, "address,owner"),
                                KeyValue.of(ValidationTags.ERROR_COUNT, "3"),
                                KeyValue.of(ValidationTags.FIELDS, "city,nickname"),
                                KeyValue.of(ValidationTags.CODES, "Mismatch,NotBlank,Size")));
    }

    @Test
    void postHandleAddsNoValidationTagsWithoutErrors() {
        Object handler = new Object();
        BeanPropertyBindingResult bindings =
                new BeanPropertyBindingResult(new FixtureForm("ok", "Berlin"), "fixtureForm");

        interceptor.preHandle(request, response, handler);
        interceptor.postHandle(request, response, handler, new ModelAndView("form", bindings.getModel()));

        assertThat(handlerTagsAtStop)
                .singleElement()
                .satisfies(tags -> assertThat(tags)
                        .extracting(KeyValue::getKey)
                        .noneMatch(key -> key.startsWith("peekaboot.validation.")));
    }

    @Test
    void postHandleAddsNoValidationTagsWithoutAModel() {
        Object handler = new Object();

        interceptor.preHandle(request, response, handler);
        interceptor.postHandle(request, response, handler, null);

        assertThat(handlerTagsAtStop)
                .singleElement()
                .satisfies(tags -> assertThat(tags)
                        .extracting(KeyValue::getKey)
                        .noneMatch(key -> key.startsWith("peekaboot.validation.")));
    }

    @Test
    void afterConcurrentHandlingStartedStopsHandlerObservation() {
        request.setRequestURI("/api/async");
        Object handler = new Object();

        interceptor.preHandle(request, response, handler);
        interceptor.afterConcurrentHandlingStarted(request, response, handler);

        assertThat(observationRegistry).hasNumberOfObservationsWithNameEqualTo("spring.handler", 1);
        assertThat(observationRegistry)
                .hasObservationWithNameEqualTo("spring.handler")
                .that()
                .hasBeenStopped();
        assertThat(observationRegistry.getCurrentObservation()).isNull();
    }

    @Test
    void preHandleOnAsyncDispatchDoesNotStartSecondObservation() {
        request.setRequestURI("/api/async");
        Object handler = new Object();

        interceptor.preHandle(request, response, handler);
        interceptor.afterConcurrentHandlingStarted(request, response, handler);

        // the container re-invokes preHandle on the ASYNC dispatch
        request.setDispatcherType(DispatcherType.ASYNC);
        interceptor.preHandle(request, response, handler);
        interceptor.postHandle(request, response, handler, null);
        interceptor.afterCompletion(request, response, handler, null);

        assertThat(observationRegistry).hasNumberOfObservationsWithNameEqualTo("spring.handler", 1);
    }

    /**
     * A {@code forward:} view runs a second DispatcherServlet dispatch inside the first
     * one's view rendering, so both dispatches call every interceptor callback against the
     * same request. The outer dispatch's view observation must survive that and be stopped
     * by its own afterCompletion: an observation left open keeps its scope on the request
     * thread, and the next request that thread serves inherits the trace context.
     */
    @Test
    void nestedDispatchLeavesNoScopeOpenOnTheThread() {
        forwardThroughNestedDispatch();

        assertThat(observationRegistry.getCurrentObservationScope())
                .as("the outer dispatch's view scope must not outlive the request")
                .isNull();
    }

    @Test
    void nestedDispatchStopsBothDispatchesObservations() {
        forwardThroughNestedDispatch();

        assertThat(stoppedObservations)
                .as("both dispatches must end their handler span and their view span")
                .containsExactly("spring.handler", "spring.handler", "spring.view.render", "spring.view.render");
    }

    /** The callback sequence DispatcherServlet produces for a handler that returns {@code forward:}. */
    private void forwardThroughNestedDispatch() {
        request.setRequestURI("/");
        Object outerHandler = new Object();
        Object forwardedHandler = new Object();

        interceptor.preHandle(request, response, outerHandler);
        interceptor.postHandle(request, response, outerHandler, new ModelAndView("forward:/users"));

        request.setDispatcherType(DispatcherType.FORWARD);
        interceptor.preHandle(request, response, forwardedHandler);
        interceptor.postHandle(request, response, forwardedHandler, new ModelAndView("users/list"));
        interceptor.afterCompletion(request, response, forwardedHandler, null);

        request.setDispatcherType(DispatcherType.REQUEST);
        interceptor.afterCompletion(request, response, outerHandler, null);
    }

    /** The server observation's context where {@link ServerHttpObservationFilter} leaves it for the request. */
    private ServerRequestObservationContext serverObservation() {
        ServerRequestObservationContext context = new ServerRequestObservationContext(request, response);
        request.setAttribute(ServerHttpObservationFilter.CURRENT_OBSERVATION_CONTEXT_ATTRIBUTE, context);
        return context;
    }

    static class TestController {
        public void getUsers() {}
    }

    /** A bean with the two properties the fixture rejects; BeanPropertyBindingResult reads the rejected values off it. */
    public static class FixtureForm {
        private final String nickname;
        private final String city;

        FixtureForm(String nickname, String city) {
            this.nickname = nickname;
            this.city = city;
        }

        public String getNickname() {
            return nickname;
        }

        public String getCity() {
            return city;
        }
    }
}
