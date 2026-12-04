package com.sky.product.internal.application;

import com.sky.context.BaseContext;
import com.sky.dto.ShoppingCartDTO;
import com.sky.entity.Product;
import com.sky.entity.ProductSku;
import com.sky.product.api.SkuCatalog;
import com.sky.entity.OrderDetail;
import com.sky.entity.ShoppingCart;
import com.sky.exception.BaseException;
import com.sky.constant.MessageConstant;
import com.sky.product.api.ShoppingCartService;
import com.sky.product.internal.persistence.ProductMapper;
import com.sky.product.internal.persistence.ShoppingCartMapper;
import com.sky.vo.ProductVO;
import com.sky.vo.ShoppingCartVO;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class ShoppingCartServiceImpl implements ShoppingCartService {
    @Autowired
    private ShoppingCartMapper shoppingCartMapper;

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private SkuCatalog skuCatalog;

    @Override
    public List<ShoppingCartVO> listWithAvailability() {
        List<ShoppingCart> rows = list();
        if (rows.isEmpty()) return Collections.emptyList();
        List<Long> productIds = rows.stream().map(ShoppingCart::getProductId).filter(Objects::nonNull)
                .distinct().collect(Collectors.toList());
        Map<Long, Product> products = productIds.isEmpty() ? Collections.emptyMap() : productMapper.selectByIds(productIds)
                .stream().collect(Collectors.toMap(Product::getId, product -> product));
        List<ProductSku> available = skuCatalog.findByProductIds(productIds);
        return rows.stream().map(row -> {
            ShoppingCartVO item = new ShoppingCartVO();
            BeanUtils.copyProperties(row, item);
            Product product = products.get(row.getProductId());
            List<ProductSku> siblings = available.stream().filter(candidate -> candidate.getProductId().equals(row.getProductId())).collect(Collectors.toList());
            ProductSku sku = siblings.stream().filter(candidate -> row.getSkuId() == null
                    ? Integer.valueOf(1).equals(candidate.getIsDefault()) : row.getSkuId().equals(candidate.getId())).findFirst().orElse(null);
            boolean variants = siblings.stream().anyMatch(candidate -> !Integer.valueOf(1).equals(candidate.getIsDefault()));
            if (product != null) { item.setName(product.getName()); item.setImage(product.getImage()); }
            if (sku != null) { item.setAmount(sku.getPrice()); item.setSpecInfo(sku.getLabel()); item.setCurrentStock(sku.getStock()); }
            String reason = null;
            if (product == null) reason = "商品已删除";
            else if (!Integer.valueOf(1).equals(product.getStatus())) reason = "商品已下架";
            else if (sku == null) reason = "规格不存在";
            else if (variants && (row.getSkuId() == null || Integer.valueOf(1).equals(sku.getIsDefault()))) reason = "请选择规格";
            else if (!Integer.valueOf(1).equals(sku.getEnabled())) reason = "规格已停用";
            else if (sku.getPrice() == null || sku.getPrice().signum() <= 0) reason = "商品价格无效";
            else if (row.getNumber() == null || row.getNumber() <= 0) reason = "商品数量无效";
            else if (sku.getStock() == null || row.getNumber() > sku.getStock()) reason = "库存不足";
            item.setInvalidReason(reason);
            item.setPurchasable(reason == null);
            return item;
        }).collect(Collectors.toList());
    }

    @Override
    public List<ShoppingCart> listSelected(List<Long> ids) {
        validateIds(ids);
        List<ShoppingCart> rows = shoppingCartMapper.selectByUserAndIds(BaseContext.getCurrentId(), ids);
        if (rows.size() != ids.size()) throw new BaseException("购物车商品不存在或已变化");
        return rows;
    }

    @Override
    @Transactional
    public void removeById(Long id) {
        if (id == null || id <= 0) throw new BaseException(MessageConstant.INVALID_PARAM);
        cleanSelected(List.of(id));
    }

    @Override
    @Transactional
    public void cleanSelected(List<Long> ids) {
        validateIds(ids);
        Long userId = BaseContext.getCurrentId();
        shoppingCartMapper.lockUserForMutation(userId);
        if (shoppingCartMapper.deleteByUserAndIds(userId, ids) != ids.size()) {
            throw new BaseException("购物车商品不存在或已变化");
        }
    }

    private void validateIds(List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.stream().anyMatch(id -> id == null || id <= 0)
                || new HashSet<>(ids).size() != ids.size()) throw new BaseException(MessageConstant.INVALID_PARAM);
    }

    @Override
    @Transactional
    public void add(ShoppingCartDTO shoppingCartDTO) {
        if (shoppingCartDTO.getCartId() != null && shoppingCartDTO.getCartId() <= 0) throw new BaseException(MessageConstant.INVALID_PARAM);
        shoppingCartMapper.lockUserForMutation(BaseContext.getCurrentId());
        ProductSku resolved = skuCatalog.resolveForPurchase(shoppingCartDTO.getProductId(), shoppingCartDTO.getSkuId());
        ProductSku sku = skuCatalog.lockForPurchase(List.of(resolved.getId())).get(resolved.getId());
        addSku(sku, 1, shoppingCartDTO.getCartId());
    }

    private void addSku(ProductSku sku, int quantity) {
        addSku(sku, quantity, null);
    }

    private void addSku(ProductSku sku, int quantity, Long cartId) {
        ShoppingCart key = ShoppingCart.builder().userId(BaseContext.getCurrentId()).productId(sku.getProductId()).skuId(sku.getId()).build();
        List<ShoppingCart> existing = shoppingCartMapper.selectItemForUpdate(key);
        ShoppingCart row = mutationRow(existing, cartId);
        long total = quantity;
        for (ShoppingCart item : existing) {
            if (item.getNumber() == null || item.getNumber() <= 0) throw new BaseException("商品数量无效");
            total += item.getNumber();
        }
        if (quantity <= 0 || total > sku.getStock() || total > Integer.MAX_VALUE) throw new BaseException(MessageConstant.STOCK_NOT_ENOUGH);
        if (row != null) {
            row.setNumber(row.getNumber() + quantity); row.setSkuId(sku.getId()); row.setSpecInfo(sku.getLabel());
            shoppingCartMapper.update(row);
        } else {
            ProductVO product = productMapper.selectById(sku.getProductId());
            key.setName(product.getName()); key.setImage(product.getImage()); key.setAmount(sku.getPrice());
            key.setSpecInfo(sku.getLabel()); key.setNumber(quantity); key.setCreateTime(LocalDateTime.now());
            shoppingCartMapper.insert(key);
        }
    }

    private ShoppingCart mutationRow(List<ShoppingCart> rows, Long cartId) {
        if (cartId == null) return rows.isEmpty() ? null : rows.get(0);
        return rows.stream().filter(row -> cartId.equals(row.getId())).findFirst()
                .orElseThrow(() -> new BaseException("购物车商品不存在或已变化"));
    }

    @Override
    public List<ShoppingCart> list() {
        ShoppingCart shoppingCart = new ShoppingCart();
        shoppingCart.setUserId(BaseContext.getCurrentId());
        return shoppingCartMapper.selectlist(shoppingCart);
    }

    @Override
    @Transactional
    public void clean() {
        Long userId = BaseContext.getCurrentId();
        shoppingCartMapper.lockUserForMutation(userId);
        shoppingCartMapper.deleteByUserId(userId);
    }

    /**
     * 删除购物车数据
     *
     * @param shoppingCartDTO
     */
    @Override
    @Transactional
    public void sub(ShoppingCartDTO shoppingCartDTO) {
        if (shoppingCartDTO.getCartId() != null && shoppingCartDTO.getCartId() <= 0) throw new BaseException(MessageConstant.INVALID_PARAM);
        shoppingCartMapper.lockUserForMutation(BaseContext.getCurrentId());
        ShoppingCart shoppingCart = new ShoppingCart();
        ProductSku sku = skuCatalog.resolveForPurchase(shoppingCartDTO.getProductId(), shoppingCartDTO.getSkuId());
        sku = skuCatalog.lockForPurchase(List.of(sku.getId())).get(sku.getId());
        shoppingCart.setProductId(sku.getProductId()); shoppingCart.setSkuId(sku.getId());
        // 设置用户id
        shoppingCart.setUserId(BaseContext.getCurrentId());
        //查询数量
        List<ShoppingCart> list = shoppingCartMapper.selectItemForUpdate(shoppingCart);
        ShoppingCart cart = mutationRow(list, shoppingCartDTO.getCartId());
        if (cart != null) {
            if (cart.getNumber() <= 1) {
                //如果数量为1则删除
                shoppingCartMapper.deleteById(cart.getId());
            } else {
                //数量减1
                cart.setNumber(cart.getNumber() - 1);
                shoppingCartMapper.update(cart);
            }
        }
    }

    @Override
    @Transactional
    public void restore(List<OrderDetail> orderDetails) {
        Long userId = BaseContext.getCurrentId();
        shoppingCartMapper.lockUserForMutation(userId);
        Map<Long, Long> quantities = new LinkedHashMap<>();
        for (OrderDetail detail : orderDetails) {
            if (detail.getNumber() == null || detail.getNumber() <= 0) throw new BaseException("商品数量无效");
            ProductSku sku = skuCatalog.resolveForPurchase(detail.getProductId(), detail.getSkuId());
            quantities.merge(sku.getId(), detail.getNumber().longValue(), Long::sum);
        }
        Map<Long, ProductSku> locked = skuCatalog.lockForPurchase(new ArrayList<>(quantities.keySet()));
        // Validate every line before writing so mixed invalid reorders never partially restore.
        for (Map.Entry<Long, Long> entry : quantities.entrySet()) {
            if (entry.getValue() > Integer.MAX_VALUE || entry.getValue() > locked.get(entry.getKey()).getStock())
                throw new BaseException(MessageConstant.STOCK_NOT_ENOUGH);
            ShoppingCart key = ShoppingCart.builder().userId(userId).productId(locked.get(entry.getKey()).getProductId()).skuId(entry.getKey()).build();
            long existing = shoppingCartMapper.selectItemForUpdate(key).stream().mapToLong(row -> row.getNumber()).sum();
            if (existing + entry.getValue() > locked.get(entry.getKey()).getStock()) throw new BaseException(MessageConstant.STOCK_NOT_ENOUGH);
        }
        for (Map.Entry<Long, Long> entry : quantities.entrySet()) addSku(locked.get(entry.getKey()), entry.getValue().intValue());
    }
}
