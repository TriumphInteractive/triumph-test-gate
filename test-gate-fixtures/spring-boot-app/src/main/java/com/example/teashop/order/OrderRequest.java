package com.example.teashop.order;

public record OrderRequest(long teaId, int quantity, boolean loyalCustomer) {
}
