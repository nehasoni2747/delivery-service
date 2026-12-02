package nl.delivery.order.api;

import jakarta.validation.Valid;
import java.util.UUID;
import nl.delivery.order.service.OrderApplicationService;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/delivery-orders")
public class OrderController {
    private final OrderApplicationService orderService;

    public OrderController(OrderApplicationService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    public ResponseEntity<?> create(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request) {
        var result = orderService.create(idempotencyKey, request);
        return switch (result.outcome()) {
            case CREATED -> ResponseEntity.created(OrderApplicationService.location(result.response().orderId()))
                    .body(result.response());
            case REPLAY -> ResponseEntity.ok(result.response());
            case IN_PROGRESS -> ResponseEntity.status(HttpStatus.ACCEPTED).header("Retry-After", "2")
                    .body(java.util.Map.of("status", "IN_PROGRESS",
                            "message", "The request is still being processed. Retry with the same idempotency key."));
            case REJECTED -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "Delivery not eligible",
                    result.code(), result.message());
            case UNAVAILABLE -> problem(HttpStatus.SERVICE_UNAVAILABLE, "Pricing unavailable",
                    result.code(), result.message());
        };
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String title, String code, String detail) {
        var problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setProperty("code", code);
        var response = ResponseEntity.status(status);
        if (status == HttpStatus.SERVICE_UNAVAILABLE) response.header("Retry-After", "2");
        return response.body(problem);
    }

    @GetMapping("/{orderId}")
    public OrderResponse get(@PathVariable UUID orderId) {
        return orderService.get(orderId);
    }
}
