package com.hassan.GrocerFlow.catalog.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/products")
public class ProductController {

    private final ProductService productService;

    public ProductController(ProductService productService) {
        this.productService = productService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ProductResponse createProduct(@Valid @RequestBody CreateProductRequest request) {
        return productService.createProduct(request);
    }

    @GetMapping
    public List<ProductResponse> listProducts(
        @RequestParam(required = false) @Positive Long categoryId,
        @RequestParam(defaultValue = "false") boolean includeInactive
    ) {
        return productService.listProducts(categoryId, includeInactive);
    }

    @GetMapping("/{id}")
    public ProductResponse getProduct(@PathVariable @Positive Long id) {
        return productService.getProduct(id);
    }

    @PutMapping("/{id}")
    public ProductResponse updateProduct(
        @PathVariable @Positive Long id,
        @Valid @RequestBody UpdateProductRequest request
    ) {
        return productService.updateProduct(id, request);
    }

    @PatchMapping("/{id}/deactivate")
    public ProductResponse deactivateProduct(@PathVariable @Positive Long id) {
        return productService.deactivateProduct(id);
    }

    @PatchMapping("/{id}/activate")
    public ProductResponse activateProduct(@PathVariable @Positive Long id) {
        return productService.activateProduct(id);
    }
}
