package com.czn.shoppingmall.service.impl;

import com.czn.shoppingmall.common.Const;
import com.czn.shoppingmall.common.ServerResponse;
import com.czn.shoppingmall.dao.CartMapper;
import com.czn.shoppingmall.dao.ProductMapper;
import com.czn.shoppingmall.domain.Cart;
import com.czn.shoppingmall.domain.Product;
import com.czn.shoppingmall.service.ICartService;
import com.czn.shoppingmall.util.BigDecimalUtil;
import com.czn.shoppingmall.util.PropertiesUtil;
import com.czn.shoppingmall.vo.CartListVo;
import com.czn.shoppingmall.vo.CartProductVo;
import com.google.common.collect.Lists;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

@Service("iCartService")
public class CartServiceImpl implements ICartService {

    Logger logger = LoggerFactory.getLogger(CartServiceImpl.class);

    @Autowired
    private CartMapper cartMapper;
    @Autowired
    private ProductMapper productMapper;

    public ServerResponse add(Integer productId, Integer count, Integer buyerId) {
        Product product = productMapper.selectByPrimaryKey(productId);
        if (null == product || product.getStatus() != Const.ProductStatus.ON_SALE) {
            return ServerResponse.createByErrorMessage("添加购物车失败，该商品不存在或者已经下架");
        }

        Cart cart = cartMapper.selectByProductIdAndBuyerId(productId, buyerId);
        if (null != cart) {
            // 已有该商品，累加数量并封顶到库存
            int newQuantity = cart.getQuantity() + count;
            if (newQuantity > product.getStock()) {
                newQuantity = product.getStock();
            }
            if (newQuantity <= 0) {
                return ServerResponse.createByErrorMessage("添加购物车失败，商品库存不足");
            }
            Cart updateCart = new Cart();
            updateCart.setId(cart.getId());
            updateCart.setQuantity(newQuantity);
            updateCart.setBuyerId(buyerId);
            updateCart.setProductId(productId);
            cartMapper.updateByPrimaryKeySelective(updateCart);
        } else {
            // 新增购物车条目，数量封顶到库存
            int actualCount = Math.min(count, product.getStock());
            if (actualCount <= 0) {
                return ServerResponse.createByErrorMessage("添加购物车失败，商品库存不足");
            }
            Cart addCart = new Cart();
            addCart.setBuyerId(buyerId);
            addCart.setStoreId(product.getStoreId());
            addCart.setProductId(productId);
            addCart.setPrice(product.getPrice());
            addCart.setQuantity(actualCount);
            addCart.setCheckStatus(Const.CartCheck.CART_CHECK);
            cartMapper.insert(addCart);
        }
        return this.list(buyerId);
    }

    public ServerResponse delete(Integer cartId, Integer buyerId) {
        cartMapper.deleteByCartIdAndBuyerId(cartId, buyerId);
        return this.list(buyerId);
    }

    @Override
    public ServerResponse deleteSelected(List<Integer> deleteIds, Integer buyerId) {
        try {
            deleteIds.stream().forEach(id -> {
                cartMapper.deleteByCartIdAndBuyerId(id, buyerId);
            });
        } catch (Exception e) {
            logger.error("delete cart error:{}", e);
            return ServerResponse.createByErrorMessage("删除购物车失败");
        }
        return ServerResponse.createBySuccessMessage("购物车商品删除成功");
    }


    public ServerResponse list(Integer buyerId) {
        CartListVo cartListVo = this.getCartListVo(buyerId);
        return ServerResponse.createBySuccessData(cartListVo);
    }


    public ServerResponse setCheckStatus(Integer cartId, Integer buyerId, Integer checkStatus) {
        cartMapper.setCheckStatus(cartId, buyerId, checkStatus);
        return this.list(buyerId);
    }

    public ServerResponse setAllCheckStatus(Integer buyerId, Integer checkStatus) {
        cartMapper.setAllCheckStatus(buyerId, checkStatus);
        return this.list(buyerId);
    }

    /**
     * 购物车角标数量：使用与列表页一致的有效数量（已同步库存），
     * 下架/售罄商品数量为0，不计入。
     */
    public ServerResponse count(Integer buyerId) {
        CartListVo cartListVo = this.getCartListVo(buyerId);
        int totalCount = 0;
        for (CartProductVo vo : cartListVo.getCartProductVoList()) {
            totalCount += vo.getQuantity();
        }
        return ServerResponse.createBySuccessData(totalCount);
    }

    /**
     * 构建购物车列表VO。
     * 内部通过 assembleCartProductVo 同步修正 DB 中的数量，
     * 确保 totalPrice / allChecked / quantity 与 DB 一致。
     */
    public CartListVo getCartListVo(Integer buyerId) {
        CartListVo cartListVo = new CartListVo();
        List<Cart> cartList = cartMapper.selectByBuyerId(buyerId);
        BigDecimal cartTotalPrice = new BigDecimal("0");
        Integer allChecked = Const.CartCheck.CART_CHECK;
        List<CartProductVo> cartProductVoList = Lists.newArrayList();
        for (Cart cart : cartList) {
            CartProductVo cartProductVo = this.assembleCartProductVo(cart);
            if (null == cartProductVo) {
                continue;
            }
            if (cartProductVo.getCheckStatus() != Const.CartCheck.CART_CHECK) {
                allChecked = Const.CartCheck.CART_UNCHECK;
            } else {
                cartTotalPrice = BigDecimalUtil.add(cartTotalPrice.doubleValue(), cartProductVo.getTotalPrice().doubleValue());
            }
            cartProductVoList.add(cartProductVo);
        }
        // 购物车为空时 allChecked 无意义，置为未选中
        if (cartProductVoList.isEmpty()) {
            allChecked = Const.CartCheck.CART_UNCHECK;
        }
        cartListVo.setAllChecked(allChecked);
        cartListVo.setCartProductVoList(cartProductVoList);
        cartListVo.setCartTotalPrice(cartTotalPrice);
        cartListVo.setImageHost(PropertiesUtil.getProperty("ftp.server.http.prefix"));
        return cartListVo;
    }

    /**
     * 组装单个购物车商品VO，同时负责修正 DB 数据：
     * <ol>
     *   <li>商品下架/不存在 → 自动取消勾选，数量置0</li>
     *   <li>库存不足 → 自动将 DB 中 cart.quantity 压到当前库存</li>
     * </ol>
     * 这样 list / count / createOrder 读取到的都是修正后的数据，
     * 避免展示层与下单逻辑之间的数量不一致。
     */
    public CartProductVo assembleCartProductVo(Cart cart) {
        Product product = productMapper.selectByPrimaryKey(cart.getProductId());

        boolean needSync = false;

        // ---- 商品不存在或已下架：取消勾选，数量归零 ----
        if (null == product || product.getStatus() != Const.ProductStatus.ON_SALE) {
            if (cart.getCheckStatus() == Const.CartCheck.CART_CHECK) {
                cartMapper.setCheckStatus(cart.getId(), cart.getBuyerId(), Const.CartCheck.CART_UNCHECK);
            }
            CartProductVo vo = new CartProductVo();
            vo.setId(cart.getId());
            vo.setBuyerId(cart.getBuyerId());
            vo.setStoreId(cart.getStoreId());
            vo.setProductId(cart.getProductId());
            vo.setQuantity(0);
            vo.setTotalPrice(new BigDecimal("0"));
            vo.setCheckStatus(Const.CartCheck.CART_UNCHECK);
            vo.setQuantityLimit(Const.CartLimit.LIMIT_FAIL);
            if (product != null) {
                vo.setSubtitle(product.getSubtitle());
                vo.setMainImageUrl(product.getMainImageUrl());
                vo.setPrice(product.getPrice());
            } else {
                vo.setPrice(new BigDecimal("0"));
            }
            return vo;
        }

        // ---- 库存校验：超过库存则同步修正 DB ----
        Integer quantity;
        if (product.getStock() >= cart.getQuantity()) {
            quantity = cart.getQuantity();
        } else {
            quantity = product.getStock();
            // 库存被扣减到0时，自动取消勾选
            if (quantity <= 0 && cart.getCheckStatus() == Const.CartCheck.CART_CHECK) {
                cartMapper.setCheckStatus(cart.getId(), cart.getBuyerId(), Const.CartCheck.CART_UNCHECK);
            }
            // 同步修正 DB 中的 cart 数量
            Cart updateCart = new Cart();
            updateCart.setId(cart.getId());
            updateCart.setQuantity(quantity);
            cartMapper.updateByPrimaryKeySelective(updateCart);
            needSync = true;
        }

        CartProductVo cartProductVo = new CartProductVo();
        cartProductVo.setId(cart.getId());
        cartProductVo.setBuyerId(cart.getBuyerId());
        cartProductVo.setStoreId(cart.getStoreId());
        cartProductVo.setProductId(cart.getProductId());
        cartProductVo.setSubtitle(product.getSubtitle());
        cartProductVo.setMainImageUrl(product.getMainImageUrl());
        cartProductVo.setPrice(product.getPrice());
        cartProductVo.setQuantity(quantity);
        cartProductVo.setTotalPrice(BigDecimalUtil.mul(product.getPrice().doubleValue(), quantity));
        cartProductVo.setCheckStatus(
                (quantity <= 0) ? Const.CartCheck.CART_UNCHECK : cart.getCheckStatus()
        );
        cartProductVo.setQuantityLimit(
                (product.getStock() >= cart.getQuantity() && quantity > 0)
                        ? Const.CartLimit.LIMIT_SUCCESS
                        : Const.CartLimit.LIMIT_FAIL
        );
        return cartProductVo;
    }

}
