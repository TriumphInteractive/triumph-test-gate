package com.example.teashop;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class LiveServerTest {

    @LocalServerPort
    int port;

    @Test
    void servesPagesOverHttp() throws Exception {
        HttpResponse<String> page = get("/teas?kind=green");

        assertEquals(200, page.statusCode());
        assertTrue(page.body().contains("Gunpowder"));
    }

    @Test
    void servesReportsFromABackgroundThread() throws Exception {
        assertTrue(get("/reports/stock").body().contains("\"packs\":1070"));
    }

    private HttpResponse<String> get(String path) throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }
}
