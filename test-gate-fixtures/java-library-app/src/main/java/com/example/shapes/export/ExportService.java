package com.example.shapes.export;

import java.util.Map;

import com.example.shapes.Drawing;

public final class ExportService {

    private final Map<String, Exporter> exporters = Map.of("csv", new CsvExporter(), "txt", new TextExporter());

    public String export(Drawing drawing, String format) {
        Exporter exporter = exporters.get(format);
        if (exporter == null) {
            throw new IllegalArgumentException("Unknown format: " + format);
        }
        return exporter.export(drawing);
    }
}
