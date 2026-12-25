import com.example.store.ShippingTable

beans = {
    shippingRates(ShippingTable) { bean ->
        bean.factoryMethod = 'standard'
        bean.lazyInit = true
    }
}
