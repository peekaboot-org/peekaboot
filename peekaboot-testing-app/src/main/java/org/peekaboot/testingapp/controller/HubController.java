package org.peekaboot.testingapp.controller;

import org.peekaboot.testingapp.showcase.ScenarioCatalogue;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class HubController {

    private final ScenarioCatalogue catalogue;

    public HubController(ScenarioCatalogue catalogue) {
        this.catalogue = catalogue;
    }

    @GetMapping("/")
    public String hub(Model model) {

        model.addAttribute("themes", catalogue.byTheme());
        return "hub";
    }
}
