package com.example.shapes.export;

import com.example.shapes.Drawing;
import com.example.shapes.Shape;
import com.example.shapes.Units;

public final class TextExporter implements Exporter {

    @Override
    public String export(Drawing drawing) {
        StringBuilder text = new StringBuilder();
        for (Shape shape : drawing.shapes()) {
            text.append("- ").append(shape.describe()).append('\n');
        }
        return text.append("Total: ").append(Units.format(drawing.totalArea())).append('\n').toString();
    }
}
