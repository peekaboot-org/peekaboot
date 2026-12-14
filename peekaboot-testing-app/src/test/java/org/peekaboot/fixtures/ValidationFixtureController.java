package org.peekaboot.fixtures;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.View;

/** Answers a form that fails Bean Validation with 200 and its errors in the model, the way a page re-renders a form. */
@Controller
public class ValidationFixtureController {

    public static final String PATH = "/fixtures/validation";

    @PostMapping(PATH)
    public ModelAndView submit(@Valid @ModelAttribute("fixtureForm") ValidationFixtureForm form, BindingResult result) {
        return new ModelAndView(new PlainTextView(result.hasErrors() ? "invalid" : "ok"));
    }

    public record ValidationFixtureForm(
            @Size(max = 3) String nickname, @NotBlank String city) {}

    /** Renders without a template engine, so the fixture's trace holds the handler and nothing a template adds. */
    private static final class PlainTextView implements View {

        private final String body;

        PlainTextView(String body) {
            this.body = body;
        }

        @Override
        public String getContentType() {
            return MediaType.TEXT_PLAIN_VALUE;
        }

        @Override
        public void render(Map<String, ?> model, HttpServletRequest request, HttpServletResponse response)
                throws IOException {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType(MediaType.TEXT_PLAIN_VALUE);
            response.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
        }
    }
}
