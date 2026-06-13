package com.czn.shoppingmall.dao;

import com.czn.shoppingmall.domain.Product;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface ProductMapper {
    int deleteByPrimaryKey(Integer id);

    int insert(Product record);

    int insertSelective(Product record);

    Product selectByPrimaryKey(Integer id);

    int updateByPrimaryKeySelective(Product record);

    int updateByPrimaryKey(Product record);

    /**
     * 原子地增加指定商品的库存(stock = stock + count)，用于订单取消时按数量回补库存。
     * 使用数据库层的原子自增，避免并发下"读-改-写"造成的库存丢失更新。
     */
    int increaseStockById(@Param("id") Integer id, @Param("count") Integer count);

    List<Product> selectByNameAndCategoryIdList(@Param("name") String name,@Param("categoryIdList") List<Integer> categoryIdList);

    List<Product> selectByStoreIdList(@Param("storeIdList") List<Integer> storeIdList);

}