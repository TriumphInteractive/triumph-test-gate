package com.example.shapes.export;

import com.example.shapes.Drawing;
import com.example.shapes.Rectangle;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CsvExporterTest {

    @Test
    void writesAHeaderAndOneLinePerShape() {
        assertEquals("shape;area in m2\nRectangle;6.0\n",
                new CsvExporter().export(new Drawing().add(new Rectangle(2, 3))));
    }
}
