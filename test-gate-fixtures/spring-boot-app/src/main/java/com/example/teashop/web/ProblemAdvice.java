package com.example.teashop.web;

import java.util.Map;
import java.util.NoSuchElementException;

import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.ResponseStatus;

import com.example.teashop.order.OrderRejectedException;

@ControllerAdvice
public class ProblemAdvice {

    @ExceptionHandler
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String notFound(NoSuchElementException problem, Model model) {
        model.addAttribute("message", problem.getMessage());
        return "problems/not-found";
    }

    @ExceptionHandler
    @ResponseBody
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> rejected(OrderRejectedException problem) {
        return Map.of("problem", problem.getMessage());
    }
}
