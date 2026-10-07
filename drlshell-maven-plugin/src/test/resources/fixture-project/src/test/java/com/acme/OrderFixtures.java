package com.acme;

/** Exists only in test sources, so it is on the test classpath and never on the runtime one. */
public class OrderFixtures {

    public static Order large() {
        Order order = new Order();
        order.setCustomer("acme");
        order.setTotal(1000);
        return order;
    }
}
