package com.example.teashop.catalog;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import com.example.teashop.pricing.PriceTag;

@Controller
@RequestMapping("/teas")
public class CatalogController {

    private final CatalogService catalog;

    public CatalogController(CatalogService catalog) {
        this.catalog = catalog;
    }

    @GetMapping
    public String list(@RequestParam(required = false) String kind, Model model) {
        model.addAttribute("teas", catalog.browse(kind));
        model.addAttribute("filter", kind == null ? "all" : kind);
        return "catalog/list";
    }

    @GetMapping("/{id}")
    public String show(@PathVariable long id, Model model) {
        Tea tea = catalog.get(id);
        model.addAttribute("tea", tea);
        model.addAttribute("price", new PriceTag(tea.priceCents()).toString());
        model.addAttribute("brewing", BrewingGuide.forKind(tea.kind()));
        return "catalog/show";
    }
}
