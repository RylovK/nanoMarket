package my.project.productservice.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import my.project.productservice.dto.ProductAvailabilityDTO;
import my.project.productservice.service.ProductService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Read-only: the stock is reserved and released by Kafka commands, see {@code InventoryCommandsListener}.
 */
@RestController
@RequestMapping("/api/v1/stocks")
@RequiredArgsConstructor
@Tag(name = "Stock API", description = "API for product stock availability")
public class StockController {

    private final ProductService productService;

    @GetMapping("/availability/{id}")
    @Operation(summary = "Get product availability by ID",
            description = "Retrieve the availability details of a specific product by its ID")
    public ResponseEntity<ProductAvailabilityDTO> getProductAvailability(
            @PathVariable
            @Parameter(description = "ID of the product to check availability") Long id) {
        ProductAvailabilityDTO availability = productService.getProductAvailability(id);
        return ResponseEntity.ok(availability);
    }
}
