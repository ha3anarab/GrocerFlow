package com.hassan.GrocerFlow.catalog.internal;

import com.hassan.GrocerFlow.catalog.CatalogApi;
import com.hassan.GrocerFlow.catalog.ProductSummary;
import com.hassan.GrocerFlow.shared.ConflictException;
import com.hassan.GrocerFlow.shared.ResourceNotFoundException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
@Transactional(readOnly = true)
public class CatalogService implements CatalogApi {

    private final CategoryRepository categoryRepository;
    private final ProductRepository productRepository;

    public CatalogService(CategoryRepository categoryRepository, ProductRepository productRepository) {
        this.categoryRepository = categoryRepository;
        this.productRepository = productRepository;
    }

    @Transactional
    public CategoryResponse createCategory(CreateCategoryRequest request) {
        String normalizedName = request.name().trim();
        if (categoryRepository.existsByNameIgnoreCase(normalizedName)) {
            throw new ConflictException("Category already exists: " + normalizedName);
        }
        Category saved = categoryRepository.save(
            Category.builder()
                .name(normalizedName)
                .description(request.description())
                .build()
        );
        return CategoryResponse.from(saved);
    }

    public List<CategoryResponse> listCategories() {
        return categoryRepository.findAll(Sort.by("id")).stream()
            .map(CategoryResponse::from)
            .toList();
    }

    @Transactional
    public ProductResponse createProduct(CreateProductRequest request) {
        Category category = categoryRepository.findById(request.categoryId())
            .orElseThrow(() -> new ResourceNotFoundException("Category not found: " + request.categoryId()));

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

    public List<ProductResponse> listProducts(Long categoryId) {
        List<Product> products = (categoryId == null)
            ? productRepository.findAllActiveWithCategory()
            : productRepository.findAllActiveByCategoryIdWithCategory(categoryId);
        return products.stream().map(ProductResponse::from).toList();
    }

    public ProductResponse getProduct(Long id) {
        return productRepository.findByIdWithCategory(id)
            .map(ProductResponse::from)
            .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + id));
    }

    @Override
    public boolean existsById(Long productId) {
        return productRepository.existsById(productId);
    }

    @Override
    public Optional<ProductSummary> findProductById(Long productId) {
        return productRepository.findByIdWithCategory(productId)
            .map(p -> new ProductSummary(
                p.getId(),
                p.getCategory().getId(),
                p.getSku(),
                p.getName(),
                p.getUnitPrice(),
                p.isActive()
            ));
    }
}
