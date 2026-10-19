package com.sky.product.internal.application;

import com.sky.entity.Product;
import com.sky.entity.ProductSku;
import com.sky.exception.BaseException;
import com.sky.product.api.SkuCatalog;
import com.sky.product.internal.persistence.ProductMapper;
import com.sky.product.internal.persistence.ProductSkuMapper;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SkuCatalogServiceImpl implements SkuCatalog {
    @Autowired private ProductMapper products;
    @Autowired private ProductSkuMapper skus;

    @Override
    public List<ProductSku> findByProductIds(List<Long> ids) {
        return ids == null || ids.isEmpty() ? Collections.emptyList() : skus.findByProductIds(ids);
    }

    @Override
    public ProductSku resolveForPurchase(Long productId, Long skuId) {
        checkProduct(products.selectProductById(productId));
        return select(skus.findByProductIds(List.of(productId)), skuId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<Long, ProductSku> lockForPurchase(List<Long> skuIds) {
        if (skuIds == null || skuIds.isEmpty()) return Collections.emptyMap();
        if (skuIds.stream().anyMatch(Objects::isNull)) throw new BaseException("规格不存在");
        List<Long> ids = skuIds.stream().distinct().sorted().collect(Collectors.toList());
        Map<Long, Long> owners = new HashMap<>();
        for (Long id : ids) {
            ProductSku row = skus.selectById(id);
            if (row == null) throw new BaseException("规格不存在");
            owners.put(id, row.getProductId());
        }
        List<Long> parentIds = owners.values().stream().distinct().sorted().collect(Collectors.toList());
        for (Long id : parentIds) checkProduct(products.selectProductForUpdate(id));
        // Current reads after parent locks must see variants committed after the identity lookup.
        Map<Long, List<ProductSku>> siblings = skus.findByProductIdsForUpdate(parentIds).stream()
                .collect(Collectors.groupingBy(ProductSku::getProductId));
        Map<Long, ProductSku> result = new LinkedHashMap<>();
        for (Long id : ids) {
            ProductSku row = skus.selectByIdForUpdate(id);
            if (row == null || !owners.get(id).equals(row.getProductId())) throw new BaseException("规格不存在或不属于商品");
            select(siblings.getOrDefault(row.getProductId(), Collections.emptyList()), id);
            checkSku(row, siblings.getOrDefault(row.getProductId(), Collections.emptyList()));
            result.put(id, row);
        }
        return result;
    }

    private void checkProduct(Product product) {
        if (product == null || !Integer.valueOf(1).equals(product.getStatus())) throw new BaseException("商品不可购买");
    }

    private ProductSku select(List<ProductSku> rows, Long skuId) {
        boolean variants = rows.stream().anyMatch(s -> !Integer.valueOf(1).equals(s.getIsDefault()));
        if (skuId == null && variants) throw new BaseException("请选择规格");
        ProductSku selected = rows.stream().filter(s -> skuId == null
                ? Integer.valueOf(1).equals(s.getIsDefault()) : skuId.equals(s.getId()))
                .findFirst().orElseThrow(() -> new BaseException("规格不存在或不属于商品"));
        checkSku(selected, rows);
        return selected;
    }

    private void checkSku(ProductSku selected, List<ProductSku> rows) {
        boolean variants = rows.stream().anyMatch(s -> !Integer.valueOf(1).equals(s.getIsDefault()));
        if (selected.getPrice() == null || selected.getPrice().signum() <= 0
                || !Integer.valueOf(1).equals(selected.getEnabled())
                || (variants && Integer.valueOf(1).equals(selected.getIsDefault()))) throw new BaseException("规格不可购买");
    }
}
