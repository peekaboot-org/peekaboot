package org.peekaboot.testingapp.controller;

import jakarta.validation.Valid;
import org.peekaboot.testingapp.inventory.InsufficientStockException;
import org.peekaboot.testingapp.inventory.UnknownProductException;
import org.peekaboot.testingapp.order.CheckoutService;
import org.peekaboot.testingapp.order.NewOrder;
import org.peekaboot.testingapp.order.OrderLimit;
import org.peekaboot.testingapp.order.OrderLimitReachedException;
import org.peekaboot.testingapp.order.OrderReport;
import org.peekaboot.testingapp.order.OrderService;
import org.peekaboot.testingapp.order.OrderSummary;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class OrderApi {

    private final OrderService orderService;

    private final OrderLimit orderLimit;

    private final CheckoutService checkoutService;

    public OrderApi(OrderService orderService, OrderLimit orderLimit, CheckoutService checkoutService) {

        this.orderService = orderService;
        this.orderLimit = orderLimit;
        this.checkoutService = checkoutService;
    }

    /** The checkout page's payment without its redirect, so a script reads this request's own trace. */
    @PostMapping("/api/checkout")
    @ResponseStatus(HttpStatus.CREATED)
    public PaidOrder checkout() {

        orderLimit.checkRoomForAnotherOrder();
        return new PaidOrder(checkoutService.checkout(CheckoutService.CUSTOMER_ID));
    }

    @GetMapping("/api/orders/{id}/report")
    public OrderReport report(@PathVariable("id") long id) {

        return orderService.buildReport(id);
    }

    @PostMapping("/api/orders")
    @ResponseStatus(HttpStatus.CREATED)
    public OrderSummary place(@Valid @RequestBody NewOrder request) {

        orderLimit.checkRoomForAnotherOrder();
        return orderService.placeOrder(request);
    }

    /** The hub's card shows a refusal's detail, so the cap explains itself there as it does on the form's error page. */
    @ExceptionHandler(OrderLimitReachedException.class)
    ProblemDetail orderLimitReached(OrderLimitReachedException limitReached) {

        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, limitReached.getMessage());
    }

    @ExceptionHandler(UnknownProductException.class)
    ProblemDetail unknownProduct(UnknownProductException unknownProduct) {

        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, unknownProduct.getMessage());
    }

    @ExceptionHandler(InsufficientStockException.class)
    ProblemDetail insufficientStock(InsufficientStockException insufficientStock) {

        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, insufficientStock.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalidOrder(MethodArgumentNotValidException invalid) {

        return invalid.getBody();
    }

    public record PaidOrder(String reference) {}
}
