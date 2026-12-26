package my.project.orderservice.service.impl;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import my.project.orderservice.dto.OrderDTO;
import my.project.orderservice.dto.OrderRequest;
import my.project.orderservice.exception.EmptyCartException;
import my.project.orderservice.exception.InsufficientStockException;
import my.project.orderservice.service.CheckoutService;
import my.project.orderservice.service.OrderService;
import my.project.orderservice.service.ProductReservationService;
import org.springframework.stereotype.Service;

/**
 * Runs the checkout and records its business metrics: the number of created orders and the duration by outcome.
 * <p>
 * Deliberately not transactional: the calls to the Cart and Product services must not hold a database connection.
 * Only {@link OrderService#createOrder} opens a transaction.
 */
@Service
public class CheckoutServiceImpl implements CheckoutService {

    private static final String ORDERS_CREATED_METRIC = "orders.created";
    private static final String CHECKOUT_DURATION_METRIC = "order.checkout.duration";
    private static final String OUTCOME_TAG = "outcome";

    private final ProductReservationService productReservationService;
    private final OrderService orderService;
    private final MeterRegistry meterRegistry;

    private final Counter ordersCreated;
    private final Timer successTimer;
    private final Timer emptyCartTimer;
    private final Timer insufficientStockTimer;
    private final Timer upstreamErrorTimer;

    public CheckoutServiceImpl(ProductReservationService productReservationService, OrderService orderService,
                               MeterRegistry meterRegistry) {
        this.productReservationService = productReservationService;
        this.orderService = orderService;
        this.meterRegistry = meterRegistry;
        // registered at startup, so that 0 is exported before the first checkout: Prometheus increase() would miss it otherwise
        this.ordersCreated = Counter.builder(ORDERS_CREATED_METRIC)
                .description("Orders created by a successful checkout")
                .register(meterRegistry);
        this.successTimer = checkoutTimer("success");
        this.emptyCartTimer = checkoutTimer("empty_cart");
        this.insufficientStockTimer = checkoutTimer("insufficient_stock");
        this.upstreamErrorTimer = checkoutTimer("upstream_error");
    }

    @Override
    public OrderDTO placeOrder(OrderRequest orderRequest) {
        Timer.Sample sample = Timer.start(meterRegistry);
        // any failure that is not a business rejection below: another service or the database
        Timer outcome = upstreamErrorTimer;
        try {
            var orderEntity = productReservationService.checkStockAndReserveProducts(orderRequest);
            OrderDTO order = orderService.createOrder(orderEntity);
            ordersCreated.increment();
            outcome = successTimer;
            return order;
        } catch (EmptyCartException e) {
            outcome = emptyCartTimer;
            throw e;
        } catch (InsufficientStockException e) {
            outcome = insufficientStockTimer;
            throw e;
        } finally {
            sample.stop(outcome);
        }
    }

    private Timer checkoutTimer(String outcome) {
        return Timer.builder(CHECKOUT_DURATION_METRIC)
                .description("Duration of the whole checkout: cart, stock reservation, saving the order")
                .tag(OUTCOME_TAG, outcome)
                .register(meterRegistry);
    }
}
