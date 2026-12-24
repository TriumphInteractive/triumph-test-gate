package com.example.shapes.export;

import java.util.stream.Collectors;

import com.example.shapes.Drawing;
import com.example.shapes.Units;

public final class CsvExporter implements Exporter {

    @Override
    public String export(Drawing drawing) {
        return drawing.shapes().stream()
                .map(shape -> shape.getClass().getSimpleName() + ";" + shape.area())
                .collect(Collectors.joining("\n", "shape;area in " + Units.SYMBOL + "\n", "\n"));
    }
}
