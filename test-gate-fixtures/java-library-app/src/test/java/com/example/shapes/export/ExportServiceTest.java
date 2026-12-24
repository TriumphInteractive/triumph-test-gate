package com.example.shapes.export;

import com.example.shapes.Drawing;
import com.example.shapes.Triangle;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ExportServiceTest {

    private final ExportService service = new ExportService();
    private final Drawing drawing = new Drawing().add(new Triangle(2, 3));

    @Test
    void picksTheExporterByFormat() {
        assertEquals("- Triangular 3.00 m2\nTotal: 3.00 m2\n", service.export(drawing, "txt"));
        assertEquals("shape;area in m2\nTriangle;3.0\n", service.export(drawing, "csv"));
    }

    @Test
    void rejectsUnknownFormats() {
        assertThrows(IllegalArgumentException.class, () -> service.export(drawing, "pdf"));
    }
}
