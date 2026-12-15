package com.hassan.GrocerFlow.catalog.internal;

import com.hassan.GrocerFlow.shared.ConflictException;
import com.hassan.GrocerFlow.shared.ResourceNotFoundException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@Transactional(readOnly = true)
public class CategoryService {

    private final CategoryRepository categoryRepository;

    public CategoryService(CategoryRepository categoryRepository) {
        this.categoryRepository = categoryRepository;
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
    public CategoryResponse updateCategory(Long id, UpdateCategoryRequest request) {
        Category category = getRequiredCategory(id);
        String normalizedName = request.name().trim();
        if (categoryRepository.existsByNameIgnoreCaseAndIdNot(normalizedName, id)) {
            throw new ConflictException("Category already exists: " + normalizedName);
        }
        category.updateDetails(normalizedName, request.description());
        Category saved = categoryRepository.saveAndFlush(category);
        return CategoryResponse.from(saved);
    }

    Category getRequiredCategory(Long id) {
        return categoryRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("Category not found: " + id));
    }
}
