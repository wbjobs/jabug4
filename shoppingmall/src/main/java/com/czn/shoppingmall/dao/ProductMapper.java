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

    List<Product> selectByNameAndCategoryIdList(@Param("name") String name,@Param("categoryIdList") List<Integer> categoryIdList);

    List<Product> selectByStoreIdList(@Param("storeIdList") List<Integer> storeIdList);

    /**
     * 原子扣减库存：UPDATE SET stock = stock - #{quantity} WHERE id = #{id} AND stock >= #{quantity}
     * 返回受影响行数，0 表示库存不足。
     */
    int reduceStock(@Param("id") Integer id, @Param("quantity") Integer quantity);

}