package com.hassan.GrocerFlow.ordering.internal;

record PlaceOrderResult(
    OrderResponse order,
    boolean created
) {
}
