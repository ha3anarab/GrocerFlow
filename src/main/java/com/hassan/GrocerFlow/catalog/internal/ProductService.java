package com.hassan.GrocerFlow.catalog.internal;

import com.hassan.GrocerFlow.catalog.ProductSummary;
import com.hassan.GrocerFlow.shared.ConflictException;
import com.hassan.GrocerFlow.shared.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
public class ProductService {

    private final ProductRepository productRepository;
    private final CategoryService categoryService;

    public ProductService(ProductRepository productRepository, CategoryService categoryService) {
        this.productRepository = productRepository;
        this.categoryService = categoryService;
    }

    @Transactional
    public ProductResponse createProduct(CreateProductRequest request) {
        Category category = categoryService.getRequiredCategory(request.categoryId());

        String normalizedSku = request.sku().trim();
        if (productRepository.existsBySku(normalizedSku)) {
            throw new ConflictException("Product SKU already exists: " + normalizedSku);
        }

        Product saved = productRepository.save(
            Product.builder()
                .category(category)
                .sku(normalizedSku)
                .name(request.name().trim())
                .description(request.description())
                .unitPrice(request.unitPrice())
                .build()
        );
        return ProductResponse.from(saved);
    }

    public List<ProductResponse> listProducts(Long categoryId, boolean includeInactive) {
        List<Product> products;
        if (includeInactive) {
            products = (categoryId == null)
                ? productRepository.findAllWithCategory()
                : productRepository.findAllByCategoryIdWithCategory(categoryId);
        } else {
            products = (categoryId == null)
                ? productRepository.findAllActiveWithCategory()
                : productRepository.findAllActiveByCategoryIdWithCategory(categoryId);
        }
        return products.stream().map(ProductResponse::from).toList();
    }

    public ProductResponse getProduct(Long id) {
        return ProductResponse.from(getRequiredProduct(id));
    }

    @Transactional
    public ProductResponse updateProduct(Long id, UpdateProductRequest request) {
        Product product = getRequiredProduct(id);
        Category category = categoryService.getRequiredCategory(request.categoryId());

        String normalizedSku = request.sku().trim();
        if (productRepository.existsBySkuAndIdNot(normalizedSku, id)) {
            throw new ConflictException("Product SKU already exists: " + normalizedSku);
        }

        product.changeCategory(category);
        product.changeSku(normalizedSku);
        product.updateDetails(request.name().trim(), request.description());
        product.changePrice(request.unitPrice());

        Product saved = productRepository.saveAndFlush(product);
        return ProductResponse.from(saved);
    }

    @Transactional
    public ProductResponse deactivateProduct(Long id) {
        Product product = getRequiredProduct(id);
        product.deactivate();
        Product saved = productRepository.saveAndFlush(product);
        return ProductResponse.from(saved);
    }

    @Transactional
    public ProductResponse activateProduct(Long id) {
        Product product = getRequiredProduct(id);
        product.activate();
        Product saved = productRepository.saveAndFlush(product);
        return ProductResponse.from(saved);
    }

    boolean existsById(Long productId) {
        return productRepository.existsById(productId);
    }

    Optional<ProductSummary> findProductSummaryById(Long productId) {
        return productRepository.findByIdWithCategory(productId)
            .map(this::toSummary);
    }

    Map<Long, ProductSummary> findProductSummariesByIds(Collection<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Map.of();
        }
        return productRepository.findAllByIdInWithCategory(productIds).stream()
            .map(this::toSummary)
            .collect(Collectors.toMap(ProductSummary::id, Function.identity()));
    }

    private ProductSummary toSummary(Product p) {
        return new ProductSummary(
            p.getId(),
            p.getCategory().getId(),
            p.getSku(),
            p.getName(),
            p.getUnitPrice(),
            p.isActive()
        );
    }

    private Product getRequiredProduct(Long id) {
        return productRepository.findByIdWithCategory(id)
            .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + id));
    }
}
