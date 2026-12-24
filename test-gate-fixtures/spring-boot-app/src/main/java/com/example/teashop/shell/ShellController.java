package com.example.teashop.shell;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ShellController {

    private final ShellWarmer warmer;

    public ShellController(ShellWarmer warmer) {
        this.warmer = warmer;
    }

    @GetMapping(path = "/", produces = MediaType.TEXT_HTML_VALUE)
    public String home() {
        return warmer.shell();
    }
}
