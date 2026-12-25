package org.peekaboot.testingapp.tracking;

import java.util.List;
import org.peekaboot.testingapp.entity.TrackingEvent;
import org.peekaboot.testingapp.repository.TrackingEventRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.server.ResponseStatusException;

@Controller
public class TrackingController {

    private final TrackingEventRepository events;

    public TrackingController(TrackingEventRepository events) {
        this.events = events;
    }

    @GetMapping("/tracking/{parcelNumber}")
    public String tracking(@PathVariable String parcelNumber, Model model) {

        List<TrackingEvent> history = events.findByParcelNumberOrderByHappenedAt(parcelNumber);
        if (history.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no parcel " + parcelNumber);
        }
        model.addAttribute("parcelNumber", parcelNumber);
        model.addAttribute("events", history);
        return "tracking";
    }
}
