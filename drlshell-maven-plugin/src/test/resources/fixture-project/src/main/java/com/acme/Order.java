package com.acme;

/** A fact for rules to match: public, a no-argument constructor, getters and setters. */
public class Order {

    private String customer;
    private int total;

    public Order() {
    }

    public String getCustomer() {
        return customer;
    }

    public void setCustomer(String customer) {
        this.customer = customer;
    }

    public int getTotal() {
        return total;
    }

    public void setTotal(int total) {
        this.total = total;
    }
}
