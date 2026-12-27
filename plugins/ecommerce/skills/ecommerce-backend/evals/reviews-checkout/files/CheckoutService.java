package com.example.orders;

import java.math.BigDecimal;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CheckoutService {

    private final ProductRepository products;
    private final OrderRepository orders;
    private final CouponRepository coupons;
    private final PaymentClient paymentClient;

    public CheckoutService(ProductRepository products, OrderRepository orders,
                           CouponRepository coupons, PaymentClient paymentClient) {
        this.products = products;
        this.orders = orders;
        this.coupons = coupons;
        this.paymentClient = paymentClient;
    }

    @Transactional
    public Order checkout(CheckoutRequest request) {
        BigDecimal total = BigDecimal.ZERO;
        for (CartItem item : request.getItems()) {
            Product product = products.findById(item.getProductId()).orElseThrow();
            if (product.getStock() < item.getQuantity()) {
                throw new OutOfStockException(product.getId());
            }
            product.setStock(product.getStock() - item.getQuantity());
            products.save(product);
            total = total.add(item.getPrice().multiply(BigDecimal.valueOf(item.getQuantity())));
        }
        Coupon coupon = coupons.findByCode(request.getCouponCode());
        if (coupon != null && coupon.getUsedCount() < coupon.getMaxUses()) {
            total = total.subtract(coupon.getDiscount());
            coupon.setUsedCount(coupon.getUsedCount() + 1);
            coupons.save(coupon);
        }
        PaymentResult result = paymentClient.charge(request.getCardToken(), total);
        if (!result.isSuccess()) {
            throw new PaymentFailedException();
        }
        return orders.save(new Order(request.getUserId(), request.getItems(), total));
    }
}
