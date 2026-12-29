package my.project.productservice.messaging;

import lombok.RequiredArgsConstructor;
import my.project.events.ReleaseStockCommand;
import my.project.events.ReserveStockCommand;
import my.project.productservice.repository.ProcessedEventRepository;
import my.project.productservice.service.ProductService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Database part of the inventory commands: the stock changes and the "processed" mark are one transaction.
 * A separate bean, because {@code @Transactional} works only on calls through the Spring proxy.
 * Every method returns {@code false} if the command was already processed and nothing was changed.
 */
@Service
@RequiredArgsConstructor
public class InventoryCommandHandler {

    private final ProductService productService;
    private final ProcessedEventRepository processedEventRepository;

    /**
     * @throws my.project.productservice.exception.OutOfStockException      if a product does not have enough stock
     * @throws my.project.productservice.exception.EntityNotFoundException if a product does not exist;
     *                                                                     both roll back the mark as well
     */
    @Transactional
    public boolean reserve(ReserveStockCommand command) {
        if (!markProcessed(command.eventId())) {
            return false;
        }
        productService.reserveProducts(command.items());
        return true;
    }

    @Transactional
    public boolean release(ReleaseStockCommand command) {
        if (!markProcessed(command.eventId())) {
            return false;
        }
        productService.releaseProducts(command.items());
        return true;
    }

    /** Marks a rejected reservation, whose own transaction has been rolled back. */
    @Transactional
    public boolean markProcessed(UUID eventId) {
        return processedEventRepository.tryMarkProcessed(eventId) == 1;
    }
}
