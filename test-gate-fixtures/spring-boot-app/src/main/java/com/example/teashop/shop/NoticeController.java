package com.example.teashop.shop;

import jakarta.annotation.PostConstruct;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.thymeleaf.ITemplateEngine;
import org.thymeleaf.context.Context;

/** Prints the notice board once, while the application starts. */
@Controller
public class NoticeController {

    private final ITemplateEngine templates;
    private String board = "";

    public NoticeController(ITemplateEngine templates) {
        this.templates = templates;
    }

    @PostConstruct
    void prepare() {
        board = print();
    }

    private String print() {
        return templates.process("shop/notices", new Context());
    }

    @GetMapping(path = "/notices", produces = MediaType.TEXT_HTML_VALUE)
    @ResponseBody
    public String notices() {
        return board;
    }
}
