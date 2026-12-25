package org.peekaboot.testingapp.returns;

import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.entity.ReturnRequest;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.peekaboot.testingapp.repository.ReturnRequestRepository;
import org.peekaboot.testingapp.showcase.OriginRedirects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

@Controller
class ReturnController {

    private final ReturnService returnService;
    private final ReturnRequestRepository returnRequestRepository;
    private final OrderRepository orderRepository;
    private final OriginRedirects originRedirects;

    ReturnController(
            ReturnService returnService,
            ReturnRequestRepository returnRequestRepository,
            OrderRepository orderRepository,
            OriginRedirects originRedirects) {

        this.returnService = returnService;
        this.returnRequestRepository = returnRequestRepository;
        this.orderRepository = orderRepository;
        this.originRedirects = originRedirects;
    }

    @GetMapping("/returns/new")
    String form(@RequestParam(name = "order", defaultValue = "") String orderReference, Model model) {

        return form(model, orderReference, "", null);
    }

    @PostMapping("/returns")
    String request(
            @RequestParam("order") String orderReference,
            @RequestParam(name = "reason", defaultValue = "") String reason,
            Model model) {

        if (reason.length() > ReturnRequest.REASON_LENGTH) {
            return form(
                    model,
                    orderReference,
                    reason,
                    "Please keep the reason to " + ReturnRequest.REASON_LENGTH + " characters.");
        }
        return returnService
                .request(orderReference, reason)
                .map(id -> originRedirects.redirectTo("/returns/" + id))
                .orElseGet(() -> form(
                        model, orderReference, reason, "We have no order with the number " + orderReference + "."));
    }

    @GetMapping("/returns/{id}")
    String confirmation(@PathVariable("id") long id, Model model) {

        ReturnRequest request = returnRequestRepository
                .findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "no return " + id));
        CustomerOrder order = orderRepository.findById(request.getOrderId()).orElseThrow();
        model.addAttribute("returnRequest", request);
        model.addAttribute("order", order);
        return "return-done";
    }

    private String form(Model model, String orderReference, String reason, String error) {

        model.addAttribute("orderReference", orderReference);
        model.addAttribute("reason", reason);
        model.addAttribute("reasonLength", ReturnRequest.REASON_LENGTH);
        model.addAttribute("error", error);
        return "return";
    }
}
