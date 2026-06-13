package com.czn.shoppingmall.service;

import com.czn.shoppingmall.common.ServerResponse;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit4.AbstractTransactionalJUnit4SpringContextTests;

import java.math.BigDecimal;

/**
 * 订单取消 + 库存回补的集成测试。
 * 直接跑在本地真实 MySQL 上, 每个用例都在事务中执行并自动回滚, 不会改动数据库数据。
 *
 * 覆盖需求中要求"跑一遍"的场景:
 *  1. 取消后重新下单           -> {@link #testReorderAfterCancelSucceeds()}
 *  2. 重复取消(幂等, 不重复回补) -> {@link #testCancelUnpaidRestoresStockAndIsIdempotent()}
 *  3. 库存不为负 / 数量精确回滚  -> 各用例对库存值做精确断言, 多明细见 {@link #testCancelRestoresStockAcrossMultipleLineItems()}
 *  4. 已支付/未支付边界         -> 未付款 {@link #testCancelUnpaidRestoresStockAndIsIdempotent()} / 已付款 {@link #testCancelPaidOrderRestoresStock()}
 *  5. 不取消已发货的订单         -> {@link #testCannotCancelShippedOrder()}
 */
@ContextConfiguration(locations = "classpath:test-applicationContext.xml")
public class OrderCancelStockTest extends AbstractTransactionalJUnit4SpringContextTests {

    @Autowired
    private IOrderService iOrderService;

    // 使用远高于种子数据自增值的 id, 且因事务回滚不会真正落库
    private static final int BUYER_ID = 990001;
    private static final int SELLER_ID = 990002;
    private static final int STORE_ID = 990010;
    private static final int PRODUCT_ID = 990100;
    private static final int ADDRESS_ID = 990200;

    private int productStock(int productId) {
        return jdbcTemplate.queryForObject(
                "select stock from shopping_mall_product where id = ?", Integer.class, productId);
    }

    private int orderStatus(long orderNo) {
        return jdbcTemplate.queryForObject(
                "select status from shopping_mall_order where order_no = ?", Integer.class, orderNo);
    }

    private void insertProduct(int id, int stock, int status) {
        jdbcTemplate.update(
                "insert into shopping_mall_product(id,category_id,store_id,name,price,stock,status,create_time,update_time) "
                        + "values(?,?,?,?,?,?,?,now(),now())",
                id, 100001, STORE_ID, "test-product-" + id, new BigDecimal("9.90"), stock, status);
    }

    private void insertOrder(long orderNo, int status) {
        jdbcTemplate.update(
                "insert into shopping_mall_order(order_no,buyer_id,address_id,payment,pay_type,postage,status,create_time) "
                        + "values(?,?,?,?,?,?,?,now())",
                orderNo, BUYER_ID, ADDRESS_ID, new BigDecimal("297.00"), 1, 0, status);
    }

    private void insertOrderEntity(long orderNo, int productId, int quantity) {
        jdbcTemplate.update(
                "insert into shopping_mall_order_entity(order_no,buyer_id,seller_id,store_id,product_id,product_name,price,quantity,total_price,create_time,update_time) "
                        + "values(?,?,?,?,?,?,?,?,?,now(),now())",
                orderNo, BUYER_ID, SELLER_ID, STORE_ID, productId, "test-product-" + productId,
                new BigDecimal("9.90"), quantity, new BigDecimal(9.90 * quantity));
    }

    /**
     * 未付款订单取消: 按明细回补库存; 再次取消必须幂等(不会把库存重复加回)。
     */
    @Test
    public void testCancelUnpaidRestoresStockAndIsIdempotent() {
        long orderNo = 9900000001L;
        // 原库存100, 下单已扣30 -> 当前70
        insertProduct(PRODUCT_ID, 70, 1);
        insertOrder(orderNo, 10); // NO_PAY
        insertOrderEntity(orderNo, PRODUCT_ID, 30);

        ServerResponse first = iOrderService.cancel(orderNo, BUYER_ID);
        Assert.assertTrue("首次取消应成功", first.isSuccess());
        Assert.assertEquals("库存应按明细回补 +30 = 100", 100, productStock(PRODUCT_ID));
        Assert.assertEquals("订单状态应为已取消(0)", 0, orderStatus(orderNo));

        // 重复取消: 不应再次回补库存
        ServerResponse second = iOrderService.cancel(orderNo, BUYER_ID);
        Assert.assertFalse("重复取消应失败/被拒绝", second.isSuccess());
        Assert.assertEquals("重复取消后库存仍为100, 不能变成130", 100, productStock(PRODUCT_ID));
    }

    /**
     * 已支付订单取消: 由于库存在下单时已扣减, 取消同样需要回补库存。
     */
    @Test
    public void testCancelPaidOrderRestoresStock() {
        long orderNo = 9900000002L;
        insertProduct(PRODUCT_ID, 70, 1);
        insertOrder(orderNo, 20); // PAID
        insertOrderEntity(orderNo, PRODUCT_ID, 30);

        ServerResponse resp = iOrderService.cancel(orderNo, BUYER_ID);
        Assert.assertTrue("已付款订单应可取消", resp.isSuccess());
        Assert.assertEquals("已付款订单取消也要回补库存", 100, productStock(PRODUCT_ID));
        Assert.assertEquals(0, orderStatus(orderNo));
    }

    /**
     * 已发货订单不可取消, 库存与订单状态都不应改变。
     */
    @Test
    public void testCannotCancelShippedOrder() {
        long orderNo = 9900000003L;
        insertProduct(PRODUCT_ID, 70, 1);
        insertOrder(orderNo, 30); // SEND
        insertOrderEntity(orderNo, PRODUCT_ID, 30);

        ServerResponse resp = iOrderService.cancel(orderNo, BUYER_ID);
        Assert.assertFalse("已发货订单不允许取消", resp.isSuccess());
        Assert.assertEquals("已发货订单取消失败, 库存不应变化", 70, productStock(PRODUCT_ID));
        Assert.assertEquals("订单状态仍应为已发货(30)", 30, orderStatus(orderNo));
    }

    /**
     * 多明细订单取消: 每个商品的数量都要被精确回滚。
     */
    @Test
    public void testCancelRestoresStockAcrossMultipleLineItems() {
        long orderNo = 9900000004L;
        int productB = PRODUCT_ID + 1;
        insertProduct(PRODUCT_ID, 70, 1); // 扣了30
        insertProduct(productB, 95, 1);   // 扣了5
        insertOrder(orderNo, 20);
        insertOrderEntity(orderNo, PRODUCT_ID, 30);
        insertOrderEntity(orderNo, productB, 5);

        ServerResponse resp = iOrderService.cancel(orderNo, BUYER_ID);
        Assert.assertTrue(resp.isSuccess());
        Assert.assertEquals("商品A回补 +30", 100, productStock(PRODUCT_ID));
        Assert.assertEquals("商品B回补 +5", 100, productStock(productB));
    }

    /**
     * 端到端: 下单耗尽库存 -> 再次下单因缺货失败 -> 取消首单回补库存 -> 重新下单成功。
     * 直接验证"取消后重新下单"是否真正恢复。
     */
    @Test
    public void testReorderAfterCancelSucceeds() {
        jdbcTemplate.update(
                "insert into shopping_mall_store(id,seller_id,category_id,store_name,status,create_time,update_time) "
                        + "values(?,?,?,?,?,now(),now())",
                STORE_ID, SELLER_ID, 100001, "test-store", 1);
        jdbcTemplate.update(
                "insert into shopping_mall_address(id,user_id,name,create_time,update_time) values(?,?,?,now(),now())",
                ADDRESS_ID, BUYER_ID, "test-addr");
        insertProduct(PRODUCT_ID, 5, 1); // 在售, 库存5
        jdbcTemplate.update(
                "insert into shopping_mall_cart(id,product_id,buyer_id,store_id,price,quantity,check_status,create_time,update_time) "
                        + "values(?,?,?,?,?,?,?,now(),now())",
                990300, PRODUCT_ID, BUYER_ID, STORE_ID, new BigDecimal("9.90"), 5, 1);

        // 第一次下单, 耗尽库存
        ServerResponse firstOrder = iOrderService.createOrder(ADDRESS_ID, BUYER_ID);
        Assert.assertTrue("首次下单应成功", firstOrder.isSuccess());
        Assert.assertEquals("下单后库存应为0", 0, productStock(PRODUCT_ID));

        // 再次下单应因缺货失败
        ServerResponse secondOrder = iOrderService.createOrder(ADDRESS_ID, BUYER_ID);
        Assert.assertFalse("缺货时再次下单应失败", secondOrder.isSuccess());

        // 取消首单, 库存应被回补
        Long firstOrderNo = jdbcTemplate.queryForObject(
                "select order_no from shopping_mall_order where buyer_id = ? order by id asc limit 1",
                Long.class, BUYER_ID);
        ServerResponse cancelResp = iOrderService.cancel(firstOrderNo, BUYER_ID);
        Assert.assertTrue("取消首单应成功", cancelResp.isSuccess());
        Assert.assertEquals("取消后库存应恢复为5", 5, productStock(PRODUCT_ID));

        // 重新下单应再次成功
        ServerResponse reorder = iOrderService.createOrder(ADDRESS_ID, BUYER_ID);
        Assert.assertTrue("取消后重新下单应成功", reorder.isSuccess());
        Assert.assertEquals("重新下单后库存再次为0", 0, productStock(PRODUCT_ID));
    }
}
