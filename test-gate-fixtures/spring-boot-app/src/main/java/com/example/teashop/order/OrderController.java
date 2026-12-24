package com.example.teashop.order;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.servlet.ModelAndView;

import com.example.teashop.catalog.CatalogService;

@Controller
@RequestMapping("/orders")
public class OrderController {

    private final OrderService orders;
    private final CatalogService catalog;

    public OrderController(OrderService orders, CatalogService catalog) {
        this.orders = orders;
        this.catalog = catalog;
    }

    @GetMapping("/new")
    public ModelAndView form(@RequestParam(defaultValue = "1") int quantity) {
        ModelAndView view = new ModelAndView("orders/form");
        view.addObject("teas", catalog.browse(null));
        view.addObject("quantity", Math.max(quantity, 1));
        return view;
    }

    @GetMapping
    public String overview(Model model) {
        model.addAttribute("size", catalog.browse(null).size());
        return "redirect:/orders/new";
    }

    @PostMapping
    @ResponseBody
    @ResponseStatus(HttpStatus.CREATED)
    public Order place(@RequestBody OrderRequest request) {
        return orders.place(request);
    }
}
