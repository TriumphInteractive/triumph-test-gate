package com.example.nursery;

import com.example.nursery.catalog.CareGuide;
import com.example.nursery.catalog.PlantCatalog;
import com.example.nursery.catalog.PlantLabel;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@Controller
public class PlantController {

    private final PlantCatalog catalog;
    private final OrderService orders;

    public PlantController(PlantCatalog catalog, OrderService orders) {
        this.catalog = catalog;
        this.orders = orders;
    }

    @GetMapping("/plants")
    public String list(Model model) {
        PlantLabel label = new PlantLabel();
        model.addAttribute("labels", catalog.all().stream().map(label::text).toList());
        return "plants/list";
    }

    @GetMapping("/plants/{code}")
    public String details(@PathVariable String code, Model model) {
        var plant = catalog.find(code).orElseThrow();
        model.addAttribute("plant", plant);
        model.addAttribute("watering", new CareGuide().watering(plant));
        model.addAttribute("delivery", orders.delivery(plant));
        return "plants/details";
    }
}
