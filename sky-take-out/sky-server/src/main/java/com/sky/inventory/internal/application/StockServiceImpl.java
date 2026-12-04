package com.sky.inventory.internal.application;

import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import com.sky.constant.CacheConstant;
import com.sky.constant.MessageConstant;
import com.sky.context.BaseContext;
import com.sky.dto.StockAdjustDTO;
import com.sky.dto.StockAlertPageQueryDTO;
import com.sky.dto.StockCheckRecordDTO;
import com.sky.dto.StockLogPageQueryDTO;
import com.sky.entity.*;
import com.sky.exception.BaseException;
import com.sky.inventory.api.InventoryService;
import com.sky.inventory.internal.persistence.InventoryProductMapper;
import com.sky.inventory.internal.persistence.StockAlertMapper;
import com.sky.inventory.internal.persistence.StockCheckPlanMapper;
import com.sky.inventory.internal.persistence.StockCheckRecordMapper;
import com.sky.inventory.internal.persistence.StockLogMapper;
import com.sky.result.PageResult;
import com.sky.observability.BusinessMetrics;
import com.sky.vo.StockAlertVO;
import com.sky.vo.StockLogVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;
import com.sky.dto.StockTransferDTO;
import com.sky.inventory.internal.persistence.InventorySkuMapper;

@Service
@Slf4j
public class StockServiceImpl implements InventoryService {
    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void initializeSkuStockLogs(List<ProductSku> skus) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw new BaseException("初始库存必须在商品创建事务内记录");
        java.util.Set<Long> ids = new java.util.HashSet<>();
        if (skus == null || skus.isEmpty()) throw new BaseException("初始规格不能为空");
        for (ProductSku sku : skus) {
            if (sku == null || sku.getId() == null || sku.getId() <= 0 || sku.getProductId() == null || sku.getProductId() <= 0
                    || sku.getStock() == null || sku.getStock() < 0 || !ids.add(sku.getId())) throw new BaseException("初始规格无效");
        }
        for (ProductSku sku : skus) {
            if (sku.getStock() == 0) continue;
            stockLogMapper.insert(StockLog.builder().productId(sku.getProductId()).skuId(sku.getId()).skuLabel(sku.getLabel())
                    .changeType(StockLog.TYPE_IN).changeQuantity(sku.getStock()).beforeStock(0).afterStock(sku.getStock())
                    .remark("商品创建初始库存").operatorId(BaseContext.getCurrentId()).createTime(LocalDateTime.now()).build());
        }
    }

    private static final String ORDER_CLOSED_ACTION = "ORDER_CLOSED";

    @Autowired
    private InventoryProductMapper productMapper;
    @Autowired
    private InventorySkuMapper skuMapper;
    @Autowired
    private StockLogMapper stockLogMapper;
    @Autowired
    private StockAlertMapper stockAlertMapper;
    @Autowired
    private StockCheckPlanMapper stockCheckPlanMapper;
    @Autowired
    private StockCheckRecordMapper stockCheckRecordMapper;
    @Autowired(required = false)
    private BusinessMetrics metrics;
    @Autowired(required = false)
    private CacheManager cacheManager;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deductStock(Long orderId, List<OrderDetail> details) {
        try {
            changeOrderStock(orderId, details, false);
        } catch (BaseException ex) {
            if (metrics != null) metrics.stockFailure(BusinessMetrics.StockOperation.DEDUCT);
            throw ex;
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void returnStock(Long orderId, List<OrderDetail> details) {
        if (details == null || details.isEmpty()) {
            log.warn("订单 {} 无明细，跳过库存归还", orderId);
            return;
        }
        for (OrderDetail detail : details) validateQuantity(detail.getNumber());
        if (productMapper.releaseOnce(orderId, ORDER_CLOSED_ACTION) == 0) return;
        changeOrderStock(orderId, details, true);
    }

    private void changeOrderStock(Long orderId, List<OrderDetail> details, boolean returning) {
        if (details == null) throw new BaseException("订单明细不能为空");
        List<OrderDetail> activeDetails = new ArrayList<>();
        for (OrderDetail detail : details) {
            validateQuantity(detail.getNumber());
            if (returning && detail.getProductId() == null && detail.getSkuId() == null) {
                log.warn("订单 {} 商品身份缺失，跳过历史库存归还", orderId);
                continue;
            }
            if (detail.getProductId() == null || (!returning && detail.getSkuId() == null))
                throw new BaseException("商品规格不能为空");
            activeDetails.add(detail);
        }
        List<Long> parentIds = activeDetails.stream().map(OrderDetail::getProductId).distinct().sorted().collect(Collectors.toList());
        Map<Long, Product> parents = new LinkedHashMap<>();
        for (Long id : parentIds) parents.put(id, productMapper.selectProductForUpdate(id));
        Map<Long, ProductSku> skus = new LinkedHashMap<>();
        if (!parentIds.isEmpty()) for (ProductSku sku : skuMapper.selectByProductIds(parentIds)) skus.put(sku.getId(), sku);
        Map<Long, Long> quantities = new TreeMap<>();
        for (OrderDetail detail : activeDetails) {
            Product parent = parents.get(detail.getProductId());
            if (returning && detail.getSkuId() == null && parent == null) {
                log.warn("商品 {} 不存在，跳过历史库存归还", detail.getProductId());
                continue;
            }
            if (parent == null) throw new BaseException(MessageConstant.STOCK_PRODUCT_NOT_FOUND);
            ProductSku sku = detail.getSkuId() == null ? skus.values().stream()
                    .filter(row -> row.getProductId().equals(parent.getId()) && Integer.valueOf(1).equals(row.getIsDefault()))
                    .findFirst().orElse(null) : skus.get(detail.getSkuId());
            requireOwner(sku, parent.getId());
            if (!returning) {
                requirePurchase(parent, sku, skus.values());
                if (detail.getAmount() == null || detail.getAmount().compareTo(sku.getPrice()) != 0
                        || !Objects.equals(detail.getSpecInfo(), sku.getLabel())) throw new BaseException("规格报价已变化");
            }
            quantities.merge(sku.getId(), detail.getNumber().longValue(), Long::sum);
        }
        Map<Long, Long> parentDeltas = new HashMap<>();
        long released = 0;
        for (Map.Entry<Long, Long> entry : quantities.entrySet()) {
            if (entry.getValue() > Integer.MAX_VALUE) throw new BaseException("库存数量超出范围");
            ProductSku sku = skus.get(entry.getKey());
            int delta = returning ? entry.getValue().intValue() : -entry.getValue().intValue();
            requireRange((long) sku.getStock() + delta);
            parentDeltas.merge(sku.getProductId(), (long) delta, Long::sum);
            if (returning) released += delta;
        }
        if (released > Integer.MAX_VALUE) throw new BaseException("归还总数量超出范围");
        for (Map.Entry<Long, Long> entry : parentDeltas.entrySet())
            requireRange((long) parents.get(entry.getKey()).getStock() + entry.getValue());
        for (Map.Entry<Long, Long> entry : quantities.entrySet()) {
            ProductSku sku = skus.get(entry.getKey());
            int delta = returning ? entry.getValue().intValue() : -entry.getValue().intValue();
            apply(sku, delta, returning ? StockLog.TYPE_RETURN : StockLog.TYPE_OUT,
                    returning ? "订单取消归还库存" : "下单扣减库存", orderId);
        }
        for (Long id : parentDeltas.keySet()) productMapper.refreshSkuTotal(id);
        if (returning) productMapper.completeRelease(orderId, ORDER_CLOSED_ACTION, (int) released);
        if (!quantities.isEmpty()) invalidateProductCacheAfterCommit();
    }

    private void requireOwner(ProductSku sku, Long productId) {
        if (sku == null || !productId.equals(sku.getProductId())) throw new BaseException("规格不存在或不属于商品");
    }

    private void requirePurchase(Product product, ProductSku sku, Collection<ProductSku> siblings) {
        boolean variants = siblings.stream().anyMatch(row -> row.getProductId().equals(product.getId())
                && !Integer.valueOf(1).equals(row.getIsDefault()));
        if (!Integer.valueOf(1).equals(product.getStatus()) || !Integer.valueOf(1).equals(sku.getEnabled())
                || sku.getPrice() == null || sku.getPrice().signum() <= 0
                || (variants && Integer.valueOf(1).equals(sku.getIsDefault()))) throw new BaseException("规格不可购买");
    }

    private void requireRange(long value) {
        if (value < 0 || value > Integer.MAX_VALUE) throw new BaseException("库存不足或超出范围");
    }

    private void apply(ProductSku sku, int delta, int type, String remark, Long orderId) {
        requireRange((long) sku.getStock() + delta);
        if (delta != 0 && skuMapper.adjustIfAvailable(sku.getId(), delta) != 1) throw new BaseException("库存变动失败");
        stockLogMapper.insert(StockLog.builder().productId(sku.getProductId()).skuId(sku.getId()).skuLabel(sku.getLabel())
                .changeType(type).changeQuantity(delta).beforeStock(sku.getStock()).afterStock(sku.getStock() + delta)
                .orderId(orderId).remark(remark).operatorId(BaseContext.getCurrentId()).createTime(LocalDateTime.now()).build());
    }

    // A null admin SKU remains compatible only for products with a single retained default.
    private ProductSku lockAdjustmentSku(Long productId, Long skuId) {
        List<ProductSku> siblings = skuMapper.selectByProductIds(List.of(productId));
        ProductSku sku = skuId == null ? (siblings.size() == 1 && Integer.valueOf(1).equals(siblings.get(0).getIsDefault())
                ? siblings.get(0) : null) : siblings.stream().filter(row -> skuId.equals(row.getId())).findFirst().orElse(null);
        requireOwner(sku, productId);
        return sku;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void transferStock(StockTransferDTO dto) {
        if (dto == null || dto.getProductId() == null || dto.getFromSkuId() == null || dto.getToSkuId() == null
                || dto.getFromSkuId().equals(dto.getToSkuId())) throw new BaseException("调拨规格无效");
        validateQuantity(dto.getQuantity());
        Product product = productMapper.selectProductForUpdate(dto.getProductId());
        if (product == null) throw new BaseException(MessageConstant.STOCK_PRODUCT_NOT_FOUND);
        long low = Math.min(dto.getFromSkuId(), dto.getToSkuId()), high = Math.max(dto.getFromSkuId(), dto.getToSkuId());
        ProductSku first = skuMapper.selectByIdForUpdate(low), second = skuMapper.selectByIdForUpdate(high);
        requireOwner(first, product.getId()); requireOwner(second, product.getId());
        ProductSku from = low == dto.getFromSkuId() ? first : second, to = low == dto.getToSkuId() ? first : second;
        requireRange((long) from.getStock() - dto.getQuantity());
        requireRange((long) to.getStock() + dto.getQuantity());
        String remark = "库存调拨 " + from.getId() + " -> " + to.getId() + (dto.getRemark() == null ? "" : ": " + dto.getRemark());
        apply(from, -dto.getQuantity(), StockLog.TYPE_ADJUST, remark, null);
        apply(to, dto.getQuantity(), StockLog.TYPE_ADJUST, remark, null);
        productMapper.refreshSkuTotal(product.getId());
        invalidateProductCacheAfterCommit();
    }

    private void invalidateProductCacheAfterCommit() {
        if (cacheManager == null) {
            return;
        }
        Runnable invalidate = () -> {
            try {
                Cache cache = cacheManager.getCache(CacheConstant.PRODUCT_CACHE);
                if (cache != null) {
                    // invalidate 立即失效，避免事务感知缓存再次延后清理。
                    cache.invalidate();
                }
            } catch (RuntimeException ex) {
                log.warn("商品缓存失效失败，异常类型：{}", ex.getClass().getName());
            }
        };
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    invalidate.run();
                }
            });
        } else {
            invalidate.run();
        }
    }

    private void validateQuantity(Integer quantity) {
        if (quantity == null || quantity <= 0) {
            throw new BaseException("库存变动数量必须大于0");
        }
    }

    @Override
    public boolean checkStock(Long productId, Integer quantity) {
        return checkSkuStock(productId, null, quantity);
    }

    @Override
    public boolean checkSkuStock(Long productId, Long skuId, Integer quantity) {
        if (productId == null || quantity == null || quantity <= 0) return false;
        Product product = productMapper.selectProductById(productId);
        if (product == null) return false;
        List<ProductSku> siblings = skuMapper.selectByProductIds(List.of(productId));
        ProductSku sku = siblings.stream().filter(row -> skuId == null ? Integer.valueOf(1).equals(row.getIsDefault())
                : skuId.equals(row.getId())).findFirst().orElse(null);
        if (sku == null) return false;
        try { requirePurchase(product, sku, siblings); } catch (BaseException ex) { return false; }
        return sku.getStock() != null && sku.getStock() >= quantity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void adjustStock(StockAdjustDTO dto) {
        if (dto == null || dto.getProductId() == null || dto.getQuantity() == null) throw new BaseException("库存参数无效");
        Product product = productMapper.selectProductForUpdate(dto.getProductId());
        if (product == null) throw new BaseException(MessageConstant.STOCK_PRODUCT_NOT_FOUND);
        ProductSku sku = lockAdjustmentSku(dto.getProductId(), dto.getSkuId());
        requireRange((long) product.getStock() + dto.getQuantity());
        apply(sku, dto.getQuantity(), StockLog.TYPE_ADJUST, dto.getRemark(), null);
        if (dto.getQuantity() != 0) {
            productMapper.refreshSkuTotal(product.getId());
            invalidateProductCacheAfterCommit();
        }
    }

    /**
     * 创建盘点计划
     */
    @Override
    public void createCheckPlan(StockCheckPlan plan) {
        plan.setStatus(StockCheckPlan.STATUS_PENDING);
        plan.setCreateUser(BaseContext.getCurrentId());
        plan.setCreateTime(LocalDateTime.now());
        stockCheckPlanMapper.insert(plan);
    }

    /**
     * 提交盘点记录
     */
    @Override
    @Transactional
    public void submitCheckRecord(StockCheckRecordDTO dto) {
        if (dto.getActualStock() == null || dto.getActualStock() < 0) {
            throw new BaseException("实盘库存不能为负数");
        }
        StockCheckPlan plan = stockCheckPlanMapper.selectById(dto.getPlanId());
        if (plan == null) {
            throw new BaseException("盘点计划不存在");
        }

        Product product = productMapper.selectProductForUpdate(dto.getProductId());
        if (product == null) {
            throw new BaseException(MessageConstant.STOCK_PRODUCT_NOT_FOUND);
        }

        ProductSku sku = lockAdjustmentSku(dto.getProductId(), dto.getSkuId());

        // 将计划状态更新为进行中
        if (plan.getStatus().equals(StockCheckPlan.STATUS_PENDING)) {
            StockCheckPlan updatePlan = StockCheckPlan.builder()
                    .id(plan.getId())
                    .status(StockCheckPlan.STATUS_IN_PROGRESS)
                    .build();
            stockCheckPlanMapper.update(updatePlan);
        }

        StockCheckRecord record = StockCheckRecord.builder()
                .planId(dto.getPlanId())
                .productId(dto.getProductId())
                .skuId(sku.getId())
                .systemStock(sku.getStock())
                .actualStock(dto.getActualStock())
                .diffQuantity(dto.getActualStock() - sku.getStock())
                .status(StockCheckRecord.STATUS_PENDING)
                .createTime(LocalDateTime.now())
                .build();
        try {
            stockCheckRecordMapper.insert(record);
        } catch (DuplicateKeyException ex) {
            throw new BaseException("该商品在此盘点计划中已有记录");
        }
    }

    /**
     * 确认盘点记录并调整库存
     */
    @Override
    @Transactional
    public void confirmCheckRecord(Long recordId) {
        StockCheckRecord record = stockCheckRecordMapper.selectById(recordId);
        if (record == null) {
            throw new BaseException("盘点记录不存在");
        }
        if (!record.getStatus().equals(StockCheckRecord.STATUS_PENDING)) {
            throw new BaseException("盘点记录已处理");
        }

        if (record.getActualStock() == null || record.getActualStock() < 0) {
            throw new BaseException("实盘库存不能为负数");
        }
        if (record.getSkuId() == null) throw new BaseException("历史孤立盘点记录不可确认");
        Product product = productMapper.selectProductForUpdate(record.getProductId());
        if (product == null) throw new BaseException(MessageConstant.STOCK_PRODUCT_NOT_FOUND);
        ProductSku sku = lockAdjustmentSku(record.getProductId(), record.getSkuId());
        if (stockCheckRecordMapper.confirmPending(recordId) == 0) throw new BaseException("盘点记录已处理");
        int diff = record.getDiffQuantity();
        requireRange((long) product.getStock() + diff);
        if (diff != 0) {
            apply(sku, diff, StockLog.TYPE_CHECK, "盘点调整", null);
            productMapper.refreshSkuTotal(product.getId());
            invalidateProductCacheAfterCommit();
        }
    }

    /**
     * 完成盘点计划
     */
    @Override
    public void completeCheckPlan(Long planId) {
        StockCheckPlan plan = stockCheckPlanMapper.selectById(planId);
        if (plan == null) {
            throw new BaseException("盘点计划不存在");
        }

        StockCheckPlan update = StockCheckPlan.builder()
                .id(planId)
                .status(StockCheckPlan.STATUS_COMPLETED)
                .completeTime(LocalDateTime.now())
                .build();
        stockCheckPlanMapper.update(update);
    }

    /**
     * 处理预警
     */
    @Override
    public void handleAlert(Long alertId, Integer status) {
        StockAlert update = StockAlert.builder()
                .id(alertId)
                .alertStatus(status)
                .handleTime(LocalDateTime.now())
                .handleUser(BaseContext.getCurrentId())
                .build();
        stockAlertMapper.update(update);
    }

    /**
     * 分页查询库存日志
     */
    @Override
    public PageResult pageQueryLogs(StockLogPageQueryDTO dto) {
        PageHelper.startPage(dto.getPage(), dto.getPageSize());
        Page<StockLogVO> page = (Page<StockLogVO>) stockLogMapper.selectPage(dto);
        return new PageResult(page.getTotal(), page.getResult());
    }

    /**
     * 分页查询预警记录
     */
    @Override
    public PageResult pageQueryAlerts(StockAlertPageQueryDTO dto) {
        PageHelper.startPage(dto.getPage(), dto.getPageSize());
        Page<StockAlertVO> page = (Page<StockAlertVO>) stockAlertMapper.selectPage(dto);
        return new PageResult(page.getTotal(), page.getResult());
    }

    /**
     * 查询盘点计划列表
     */
    @Override
    public List<StockCheckPlan> listCheckPlans() {
        return stockCheckPlanMapper.selectAll();
    }

    /**
     * 查询盘点记录
     */
    @Override
    public List<StockCheckRecord> listCheckRecords(Long planId) {
        return stockCheckRecordMapper.selectByPlanId(planId);
    }
}
