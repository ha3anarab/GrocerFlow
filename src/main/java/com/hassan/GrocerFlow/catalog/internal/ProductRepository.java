package com.hassan.GrocerFlow.catalog.internal;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ProductRepository extends JpaRepository<Product, Long> {

    boolean existsBySku(String sku);

    boolean existsBySkuAndIdNot(String sku, Long id);

    @Query("select p from Product p join fetch p.category where p.active = true order by p.id")
    List<Product> findAllActiveWithCategory();

    @Query("select p from Product p join fetch p.category where p.active = true and p.category.id = :categoryId order by p.id")
    List<Product> findAllActiveByCategoryIdWithCategory(Long categoryId);

    @Query("select p from Product p join fetch p.category order by p.id")
    List<Product> findAllWithCategory();

    @Query("select p from Product p join fetch p.category where p.category.id = :categoryId order by p.id")
    List<Product> findAllByCategoryIdWithCategory(Long categoryId);

    @Query("select p from Product p join fetch p.category where p.id = :id")
    Optional<Product> findByIdWithCategory(Long id);

    @Query("select p from Product p join fetch p.category where p.id in :ids")
    List<Product> findAllByIdInWithCategory(Collection<Long> ids);
}
