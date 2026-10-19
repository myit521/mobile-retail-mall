package com.sky.product.internal.application;


import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import com.sky.constant.CacheConstant;
import com.sky.constant.MessageConstant;
import com.sky.dto.ProductDTO;
import com.sky.dto.ProductSkuDTO;
import com.sky.entity.ProductSku;
import com.sky.vo.ProductSkuVO;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Set;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.sky.dto.ProductPageQueryDTO;
import com.sky.entity.PhoneModel;
import com.sky.entity.Product;
import com.sky.entity.ProductPhoneModel;
import com.sky.entity.ProductSpec;
import com.sky.exception.BaseException;
import com.sky.product.api.ProductService;
import com.sky.product.internal.persistence.PhoneModelMapper;
import com.sky.product.internal.persistence.ProductPhoneModelMapper;
import com.sky.product.internal.persistence.ProductSpecMapper;
import com.sky.product.internal.persistence.ProductMapper;
import com.sky.result.PageResult;
import com.sky.vo.ProductVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@Slf4j
public class ProductServiceImpl implements ProductService {
    @Autowired
    private ProductMapper productMapper;
    @Autowired private com.sky.product.internal.persistence.ProductSkuMapper productSkuMapper;
    @Autowired private com.sky.inventory.api.InventoryService inventoryService;
    @Autowired
    private ProductSpecMapper productSpecMapper;
    @Autowired
    private ProductPhoneModelMapper productPhoneModelMapper;
    @Autowired
    private PhoneModelMapper phoneModelMapper;
    @Autowired(required = false)
    private CacheManager cacheManager;

    @Transactional
    @Override
    public Long save(ProductDTO productDTO) {
        log.info("新增商品，参数：{}",productDTO);
        List<ProductSku> skuRows = newSkuRows(productDTO);
        Product product = new Product();
        //拷贝
        BeanUtils.copyProperties(productDTO,product);
        product.setPrice(displayPrice(skuRows));
        product.setStock(totalStock(skuRows));
        productMapper.insertProduct(product);
        for (ProductSku sku : skuRows) {
            sku.setProductId(product.getId());
            productSkuMapper.insert(sku);
        }
        inventoryService.initializeSkuStockLogs(skuRows);

        //新增商品规格
        List<ProductSpec> specList = productDTO.getSpecList();
        if(specList != null && !specList.isEmpty()){
            for (ProductSpec spec : specList) {
                spec.setProductId(product.getId());
            }
            productSpecMapper.insertProductSpec(specList);
        }

        //新增商品与手机型号关联
        List<Long> phoneModelIds = productDTO.getPhoneModelIds();
        if(phoneModelIds != null && !phoneModelIds.isEmpty()){
            List<ProductPhoneModel> productPhoneModels = new ArrayList<>();
            for (Long phoneModelId : phoneModelIds) {
                ProductPhoneModel ppm = ProductPhoneModel.builder()
                        .productId(product.getId())
                        .phoneModelId(phoneModelId)
                        .build();
                productPhoneModels.add(ppm);
            }
            productPhoneModelMapper.insertBatch(productPhoneModels);
        }
        invalidateProductCacheAfterCommit();
        return product.getId();
    }

    @Override
    public PageResult page(ProductPageQueryDTO productPageQueryDTO) {
        //设置默认值，防止前端传递空值导致类型转换失败
        Integer pageNum = productPageQueryDTO.getPage() == null ? 1 : productPageQueryDTO.getPage();
        Integer pageSize = productPageQueryDTO.getPageSize() == null ? 10 : productPageQueryDTO.getPageSize();
        
        //开启分页
        PageHelper.startPage(pageNum, pageSize);
        Page<ProductVO> page =(Page<ProductVO>) productMapper.selectProductPage(productPageQueryDTO);
        log.info("商品分页查询结果：{}",page);
        enrichViews(page.getResult());
        //封装分页结果
        return new PageResult(page.getTotal(),page.getResult());
    }

    @Transactional
    @Override
    public void delete(List<Long> ids) {

        if (ids == null || ids.isEmpty()) return;
        List<Long> sorted = ids.stream().distinct().sorted().collect(Collectors.toList());
        for (Long id : sorted) {
            Product product = productMapper.selectProductForUpdate(id);
            if (product != null && Integer.valueOf(1).equals(product.getStatus())) {
                throw new BaseException(MessageConstant.DISH_ON_SALE);
            }
        }
        List<ProductSku> rows = productSkuMapper.findByProductIdsForUpdate(sorted);
        if (rows.stream().anyMatch(row -> row.getStock() != 0) || productSkuMapper.countReferences(sorted) > 0) {
            throw new BaseException("商品仍有库存或业务记录，不能删除");
        }
        productSkuMapper.deleteByProductIds(sorted);
        productMapper.deleteByIds(ids);
        productSpecMapper.deleteByProductIds(ids);
        //删除商品与手机型号关联
        productPhoneModelMapper.deleteByProductIds(ids);
        invalidateProductCacheAfterCommit();
    }

    @Override
    public List<Product> list(Long categoryId) {
        return productMapper.selectByCategoryId(categoryId);
    }

    @Override
    public ProductVO getById(Long id) {

        ProductVO productVO = productMapper.selectById(id);
        if (productVO == null) return null;
        enrichViews(Collections.singletonList(productVO));
        return productVO;
    }

    @Override
    @Transactional
    public void startOrStop(Integer status, Long id) {
        if (productMapper.selectProductForUpdate(id) == null) throw new BaseException("商品不存在");
        Product product = Product.builder()
                .id(id)
                .status(status)
                .build();
        productMapper.updateProduct(product);
        invalidateProductCacheAfterCommit();

    }

    @Transactional
    @Override
    public void update(ProductDTO productDTO) {
        log.info("修改商品：{}", productDTO);
        
        // 1. 检查商品是否存在
        Product existingProduct = productMapper.selectProductForUpdate(productDTO.getId());
        if (existingProduct == null) {
            throw new BaseException("商品不存在，无法更新");
        }
        
        List<ProductSku> current = productSkuMapper.findByProductIdsForUpdate(Collections.singletonList(productDTO.getId()));
        List<ProductSku> configured = editedSkuRows(productDTO, current);
        // 2. 更新商品基本信息
        Product product = new Product();
        BeanUtils.copyProperties(productDTO, product, "stock");
        product.setPrice(displayPrice(configured));
        productMapper.updateProduct(product);
        releaseChangedSkuLabels(current, configured);
        for (ProductSku sku : configured) {
            if (sku.getId() == null) productSkuMapper.insert(sku);
            else productSkuMapper.updateMetadata(sku);
        }
        productMapper.updateSkuTotals(productDTO.getId(), product.getPrice(), totalStock(configured));
        
        // 3. 更新商品规格
        productSpecMapper.deleteByProductIds(Collections.singletonList(productDTO.getId()));
        if (productDTO.getSpecList() != null && !productDTO.getSpecList().isEmpty()) {
            for (ProductSpec spec : productDTO.getSpecList()) {
                spec.setProductId(productDTO.getId());
            }
            productSpecMapper.insertProductSpec(productDTO.getSpecList());
        }
        
        // 4. 更新商品与手机型号关联
        productPhoneModelMapper.deleteByProductId(productDTO.getId());
        List<Long> phoneModelIds = productDTO.getPhoneModelIds();
        if (phoneModelIds != null && !phoneModelIds.isEmpty()) {
            List<ProductPhoneModel> productPhoneModels = new ArrayList<>();
            for (Long phoneModelId : phoneModelIds) {
                ProductPhoneModel ppm = ProductPhoneModel.builder()
                        .productId(productDTO.getId())
                        .phoneModelId(phoneModelId)
                        .build();
                productPhoneModels.add(ppm);
            }
            productPhoneModelMapper.insertBatch(productPhoneModels);
        }
        invalidateProductCacheAfterCommit();
    }

    /**
     * 条件查询商品和规格（按分类）
     * @param product
     * @return
     */
    @Override
    @Cacheable(value = CacheConstant.PRODUCT_CACHE, key = "'category:' + #product.categoryId", unless = "#result == null || #result.isEmpty()")
    public List<ProductVO> listWithFlavor(Product product) {
        List<Product> productList;
        if (product.getStatus() == null) {
            productList = productMapper.selectByCategoryId(product.getCategoryId());
        } else {
            productList = productMapper.selectByCategoryIdAndStatus(product.getCategoryId(), product.getStatus());
        }

        return enrichProductVOList(productList);
    }

    /**
     * 根据手机型号ID查询商品
     * @param phoneModelId
     * @return
     */
    @Override
    @Cacheable(value = CacheConstant.PRODUCT_CACHE, key = "'phoneModel:' + #phoneModelId", unless = "#result == null || #result.isEmpty()")
    public List<ProductVO> listByPhoneModelId(Long phoneModelId) {
        List<Product> productList = productMapper.selectByPhoneModelId(phoneModelId);
        return enrichProductVOList(productList);
    }

    @Override
    public List<ProductVO> search(String keyword) {
        if (keyword == null || keyword.trim().isEmpty()) {
            return Collections.emptyList();
        }

        List<ProductVO> searchedProducts = productMapper.searchByKeyword(keyword.trim());
        if (searchedProducts == null || searchedProducts.isEmpty()) {
            return Collections.emptyList();
        }

        enrichViews(searchedProducts);

        return searchedProducts;
    }

    private List<ProductVO> enrichProductVOList(List<Product> productList) {
        if (productList == null || productList.isEmpty()) {
            return new ArrayList<>();
        }

        List<ProductVO> productVOList = new ArrayList<>();
        for (Product p : productList) {
            ProductVO view = new ProductVO();
            BeanUtils.copyProperties(p, view);
            productVOList.add(view);
        }
        enrichViews(productVOList);

        return productVOList;
    }

    private void enrichViews(List<ProductVO> views) {
        if (views == null || views.isEmpty()) return;
        List<Long> ids = views.stream().map(ProductVO::getId).collect(Collectors.toList());
        Map<Long, List<ProductSpec>> specs = buildSpecMap(ids);
        Map<Long, List<PhoneModel>> phones = buildPhoneModelMap(ids);
        Map<Long, List<ProductSku>> skuMap = productSkuMapper.findByProductIds(ids).stream()
                .collect(Collectors.groupingBy(ProductSku::getProductId));
        for (ProductVO view : views) {
            view.setSpecList(specs.getOrDefault(view.getId(), Collections.emptyList()));
            view.setPhoneModelList(phones.getOrDefault(view.getId(), Collections.emptyList()));
            List<ProductSku> rows = skuMap.getOrDefault(view.getId(), Collections.emptyList());
            view.setRequiresSkuChoice(rows.stream().anyMatch(row -> !Integer.valueOf(1).equals(row.getIsDefault())));
            view.setSkus(rows.stream().map(row -> {
                ProductSkuVO sku = new ProductSkuVO();
                BeanUtils.copyProperties(row, sku);
                return sku;
            }).collect(Collectors.toList()));
        }
    }

    private List<ProductSku> newSkuRows(ProductDTO dto) {
        List<ProductSku> rows = new ArrayList<>();
        if (dto.getSkus() == null) {
            ProductSkuDTO legacy = new ProductSkuDTO();
            legacy.setLabel("默认规格");
            legacy.setPrice(dto.getPrice());
            legacy.setEnabled(1);
            legacy.setInitialStock(dto.getStock());
            rows.add(configuredSku(legacy, null, true, true));
        } else {
            if (dto.getSkus().isEmpty()) throw new BaseException("规格列表不能为空");
            rows.add(ProductSku.builder().label("默认规格").price(BigDecimal.ZERO).stock(0).enabled(0).isDefault(1).build());
            for (ProductSkuDTO row : dto.getSkus()) rows.add(configuredSku(row, null, true, false));
        }
        validateTotalsAndLabels(rows);
        return rows;
    }

    private List<ProductSku> editedSkuRows(ProductDTO dto, List<ProductSku> current) {
        if (current.isEmpty()) throw new BaseException("商品规格不存在");
        List<ProductSku> rows = new ArrayList<>();
        if (dto.getSkus() == null) {
            for (ProductSku existing : current) {
                ProductSku copy = new ProductSku();
                BeanUtils.copyProperties(existing, copy);
                if (current.size() == 1 && Integer.valueOf(1).equals(copy.getIsDefault()) && dto.getPrice() != null) {
                    validatePrice(dto.getPrice(), copy.getEnabled());
                    copy.setPrice(dto.getPrice());
                }
                rows.add(copy);
            }
            return rows;
        }
        if (dto.getSkus().isEmpty()) throw new BaseException("规格列表不能为空");
        Map<Long, ProductSku> byId = current.stream().collect(Collectors.toMap(ProductSku::getId, row -> row));
        Set<Long> submitted = new HashSet<>();
        for (ProductSkuDTO input : dto.getSkus()) {
            if (input == null) throw new BaseException("规格不能为空");
            ProductSku existing = null;
            if (input.getId() != null) {
                existing = byId.get(input.getId());
                if (existing == null || !submitted.add(input.getId())) throw new BaseException("规格ID重复或不属于商品");
            }
            ProductSku row = configuredSku(input, existing, false, existing != null && Integer.valueOf(1).equals(existing.getIsDefault()));
            row.setProductId(dto.getId());
            rows.add(row);
        }
        if (submitted.size() != current.size()) throw new BaseException("必须保留所有已有规格");
        if (rows.stream().anyMatch(row -> !Integer.valueOf(1).equals(row.getIsDefault()))) {
            rows.stream().filter(row -> Integer.valueOf(1).equals(row.getIsDefault())).forEach(row -> row.setEnabled(0));
        }
        validateTotalsAndLabels(rows);
        return rows;
    }

    private void releaseChangedSkuLabels(List<ProductSku> current, List<ProductSku> configured) {
        Map<Long, String> finalLabels = configured.stream().filter(row -> row.getId() != null)
                .collect(Collectors.toMap(ProductSku::getId, ProductSku::getLabel));
        Set<String> reserved = current.stream().map(ProductSku::getLabel).collect(Collectors.toSet());
        configured.forEach(row -> reserved.add(row.getLabel()));
        // Free changed labels before final writes so swaps/reuse satisfy the unique key at every step.
        for (ProductSku row : current) {
            if (row.getLabel().equals(finalLabels.get(row.getId()))) continue;
            int suffix = 0;
            String temporary;
            do {
                temporary = "__sku_edit_" + row.getId() + "_" + suffix++;
            } while (!reserved.add(temporary));
            productSkuMapper.updateLabel(row.getId(), row.getProductId(), temporary);
        }
    }

    private ProductSku configuredSku(ProductSkuDTO input, ProductSku existing, boolean creating, boolean isDefault) {
        if (input == null) throw new BaseException("规格不能为空");
        if (creating && input.getId() != null) throw new BaseException("新增规格不能指定ID");
        String label = input.getLabel() == null ? "" : input.getLabel().trim();
        if (label.isEmpty() || label.length() > 100) throw new BaseException("规格名称长度必须为1到100");
        Integer enabled = input.getEnabled() == null ? 1 : input.getEnabled();
        if (enabled != 0 && enabled != 1) throw new BaseException("规格状态无效");
        validatePrice(input.getPrice(), enabled);
        if (!creating && input.getInitialStock() != null && (existing != null || input.getInitialStock() != 0)) {
            throw new BaseException("已有商品不能设置初始库存");
        }
        int stock = existing != null ? existing.getStock() : creating && input.getInitialStock() != null ? input.getInitialStock() : 0;
        if (stock < 0) throw new BaseException("库存不能为负数");
        return ProductSku.builder().id(existing == null ? null : existing.getId())
                .productId(existing == null ? null : existing.getProductId()).label(label).price(input.getPrice())
                .stock(stock).enabled(enabled).isDefault(isDefault ? 1 : 0).build();
    }

    private void validatePrice(BigDecimal price, Integer enabled) {
        if (price == null || price.signum() < 0 || price.scale() > 2 || price.compareTo(new BigDecimal("99999999.99")) > 0
                || (Integer.valueOf(1).equals(enabled) && price.signum() == 0)) throw new BaseException("规格价格无效");
    }

    private void validateTotalsAndLabels(List<ProductSku> rows) {
        Set<String> labels = new HashSet<>();
        for (ProductSku row : rows) if (!labels.add(row.getLabel())) throw new BaseException("规格名称重复");
        totalStock(rows);
    }

    private int totalStock(List<ProductSku> rows) {
        long total = 0;
        for (ProductSku row : rows) total += row.getStock();
        if (total > Integer.MAX_VALUE) throw new BaseException("商品总库存超出范围");
        return (int) total;
    }

    private BigDecimal displayPrice(List<ProductSku> rows) {
        return rows.stream().filter(row -> Integer.valueOf(1).equals(row.getEnabled())).map(ProductSku::getPrice)
                .min(BigDecimal::compareTo).orElseGet(() -> rows.stream().map(ProductSku::getPrice).min(BigDecimal::compareTo).orElseThrow(() -> new BaseException("商品规格不存在")));
    }

    private void invalidateProductCacheAfterCommit() {
        if (cacheManager == null) return;
        Runnable invalidate = () -> {
            try {
                Cache cache = cacheManager.getCache(CacheConstant.PRODUCT_CACHE);
                if (cache != null) cache.invalidate();
            } catch (RuntimeException ex) {
                log.warn("商品缓存失效失败，异常类型：{}", ex.getClass().getName());
            }
        };
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { invalidate.run(); }
            });
        } else invalidate.run();
    }

    private Map<Long, List<ProductSpec>> buildSpecMap(List<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return new HashMap<>();
        }
        List<ProductSpec> specList = productSpecMapper.selectByProductIds(productIds);
        if (specList == null || specList.isEmpty()) {
            return new HashMap<>();
        }
        return specList.stream().collect(Collectors.groupingBy(ProductSpec::getProductId));
    }

    private Map<Long, List<PhoneModel>> buildPhoneModelMap(List<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return new HashMap<>();
        }
        List<ProductPhoneModel> relations = productPhoneModelMapper.selectByProductIds(productIds);
        if (relations == null || relations.isEmpty()) {
            return new HashMap<>();
        }

        List<Long> phoneModelIds = relations.stream()
                .map(ProductPhoneModel::getPhoneModelId)
                .distinct()
                .collect(Collectors.toList());
        if (phoneModelIds.isEmpty()) {
            return new HashMap<>();
        }

        List<PhoneModel> phoneModels = phoneModelMapper.selectByIds(phoneModelIds);
        if (phoneModels == null || phoneModels.isEmpty()) {
            return new HashMap<>();
        }

        Map<Long, PhoneModel> phoneModelById = phoneModels.stream()
                .collect(Collectors.toMap(PhoneModel::getId, p -> p));

        Map<Long, List<PhoneModel>> phoneModelMap = new HashMap<>();
        for (ProductPhoneModel relation : relations) {
            PhoneModel model = phoneModelById.get(relation.getPhoneModelId());
            if (model == null) {
                continue;
            }
            phoneModelMap.computeIfAbsent(relation.getProductId(), key -> new ArrayList<>()).add(model);
        }
        return phoneModelMap;
    }

}
