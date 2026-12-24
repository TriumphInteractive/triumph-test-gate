package com.example.teashop.shop;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;

/** Spring creates a proxy of this controller, injects a setting, and calls two more methods for each request. */
@Controller
@Transactional(readOnly = true)
public class TastingController {

    private int seats;

    @Value("${shop.tasting-seats:6}")
    public void setSeats(int seats) {
        this.seats = seats;
    }

    @InitBinder
    public void refuseIds(WebDataBinder binder) {
        binder.setDisallowedFields("id");
    }

    @ModelAttribute("seats")
    public int seats() {
        return seats;
    }

    @GetMapping("/tastings")
    public String tastings(Model model) {
        model.addAttribute("day", "Friday");
        return "shop/tastings";
    }
}
