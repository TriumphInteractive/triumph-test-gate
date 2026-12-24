package com.example.teashop.shell;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.thymeleaf.ITemplateEngine;
import org.thymeleaf.context.Context;

/** Renders the page shell while the application starts, so that the first visitor does not wait for it. */
@Component
public class ShellWarmer implements ApplicationRunner {

    private final ITemplateEngine templates;
    private volatile String shell = "";

    public ShellWarmer(ITemplateEngine templates) {
        this.templates = templates;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        Context context = new Context();
        context.setVariable("slogan", slogan());
        shell = templates.process("shell/page", context);
    }

    private String slogan() {
        return "Leaves, not bags";
    }

    public String shell() {
        return shell;
    }
}
