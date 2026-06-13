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
        Cart cart = cartMapper.selectByProductIdAndBuyerId(productId, buyerId);
        if (null != cart) {
            Cart updateCart = new Cart();
            updateCart.setId(cart.getId());
            updateCart.setQuantity(cart.getQuantity() + count);
            updateCart.setBuyerId(buyerId);
            updateCart.setProductId(productId);
            cartMapper.updateByPrimaryKeySelective(updateCart);
        } else {
            Product product = productMapper.selectByPrimaryKey(productId);
            if (null == product) {
                return ServerResponse.createByErrorMessage("添加购物车失败，该商品不存在或者已经下架");
            }
            Cart addCart = new Cart();
            addCart.setBuyerId(buyerId);
            addCart.setStoreId(product.getStoreId());
            addCart.setProductId(productId);
            addCart.setPrice(product.getPrice());
            addCart.setQuantity(count);
            addCart.setCheckStatus(Const.CartCheck.CART_CHECK);
            cartMapper.insert(addCart);
        }
       return this.list(buyerId);
    }

    public ServerResponse delete(Integer cartId, Integer buyerId) {
        cartMapper.deleteByCartIdAndBuyerId(cartId,buyerId);
        return this.list(buyerId);
    }

    @Override
    public ServerResponse deleteSelected(List<Integer> deleteIds, Integer buyerId) {
        try {
            deleteIds.stream().forEach(id -> {
                cartMapper.deleteByCartIdAndBuyerId(id,buyerId);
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

    public ServerResponse count(Integer buyerId) {
        int count = 0;
        List<Cart> cartList = cartMapper.selectByBuyerId(buyerId);
        for (Cart cart : cartList) {
            Product product = productMapper.selectByPrimaryKey(cart.getProductId());
            // 角标数量与列表展示口径一致：只统计实际可下单的数量
            count += this.getEffectiveQuantity(cart, product);
        }
        return ServerResponse.createBySuccessData(count);
    }

    public CartListVo getCartListVo(Integer buyerId) {
        CartListVo cartListVo = new CartListVo();
        List<Cart> cartList = cartMapper.selectByBuyerId(buyerId);
        BigDecimal cartTotalPrice = new BigDecimal("0");
        Integer allChecked = Const.CartCheck.CART_CHECK;
        List<CartProductVo> cartProductVoList = Lists.newArrayList();
        for (Cart cart : cartList) {
            Product product = productMapper.selectByPrimaryKey(cart.getProductId());
            // 商品被删除或已下架：从列表中剔除，并取消其勾选状态，
            // 保证 count、总价、下单都不会再把它算进去
            if (null == product || product.getStatus() != Const.ProductStatus.ON_SALE) {
                this.forceUncheck(cart, buyerId);
                continue;
            }
            // 实际可下单数量 = min(用户期望数量, 现有库存)，不改写数据库里用户的期望数量
            int effectiveQuantity = this.getEffectiveQuantity(cart, product);
            // 库存为 0 时没有可下单数量，取消勾选，避免页面看着能结算、下单却失败
            if (effectiveQuantity <= 0) {
                this.forceUncheck(cart, buyerId);
            }
            CartProductVo cartProductVo = this.assembleCartProductVo(cart, product, effectiveQuantity);
            if (Const.CartCheck.CART_CHECK.equals(cartProductVo.getCheckStatus())) {
                cartTotalPrice = BigDecimalUtil.add(cartTotalPrice.doubleValue(), cartProductVo.getTotalPrice().doubleValue());
            } else {
                allChecked = Const.CartCheck.CART_UNCHECK;
            }
            cartProductVoList.add(cartProductVo);
        }
        cartListVo.setAllChecked(allChecked);
        cartListVo.setCartProductVoList(cartProductVoList);
        cartListVo.setCartTotalPrice(cartTotalPrice);
        cartListVo.setImageHost(PropertiesUtil.getProperty("ftp.server.http.prefix"));
        return cartListVo;
    }

    /**
     * 计算购物车某条记录实际可下单的数量。
     * 商品不存在或已下架返回 0，否则返回 min(用户期望数量, 现有库存)。
     * 列表展示、角标 count、下单校验统一使用该口径，避免链路不一致。
     */
    private int getEffectiveQuantity(Cart cart, Product product) {
        if (null == product || product.getStatus() != Const.ProductStatus.ON_SALE) {
            return 0;
        }
        return Math.min(cart.getQuantity(), product.getStock());
    }

    /**
     * 当购物车记录仍为勾选状态时，将其取消勾选并同步到数据库。
     * 用于商品下架或库存不足导致无法下单的场景，使勾选状态与展示、下单保持一致。
     */
    private void forceUncheck(Cart cart, Integer buyerId) {
        if (Const.CartCheck.CART_CHECK.equals(cart.getCheckStatus())) {
            cartMapper.setCheckStatus(cart.getId(), buyerId, Const.CartCheck.CART_UNCHECK);
            cart.setCheckStatus(Const.CartCheck.CART_UNCHECK);
        }
    }

    private CartProductVo assembleCartProductVo(Cart cart, Product product, int effectiveQuantity) {
        CartProductVo cartProductVo = new CartProductVo();
        cartProductVo.setId(cart.getId());
        cartProductVo.setBuyerId(cart.getBuyerId());
        cartProductVo.setStoreId(cart.getStoreId());
        cartProductVo.setProductId(cart.getProductId());
        cartProductVo.setSubtitle(product.getSubtitle());
        cartProductVo.setMainImageUrl(product.getMainImageUrl());
        cartProductVo.setPrice(product.getPrice());
        cartProductVo.setQuantity(effectiveQuantity);
        // 期望数量超过库存（被压到库存）时标记限购失败，前端据此提示库存不足
        if (effectiveQuantity < cart.getQuantity()) {
            cartProductVo.setQuantityLimit(Const.CartLimit.LIMIT_FAIL);
        } else {
            cartProductVo.setQuantityLimit(Const.CartLimit.LIMIT_SUCCESS);
        }
        cartProductVo.setTotalPrice(BigDecimalUtil.mul(product.getPrice().doubleValue(), effectiveQuantity));
        cartProductVo.setCheckStatus(cart.getCheckStatus());
        return cartProductVo;
    }

}
