package com.triumphinteractive.testgate.buildchecks;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Verifies that every published module and every dependency declared in the Gradle plugin POM is already available on
 * Maven Central before publishing to the Gradle Plugin Portal.
 */
final class CentralChecker {

    static final String DEFAULT_REPOSITORY_URL = "https://repo1.maven.org/maven2";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final Pattern COORDINATE = Pattern.compile(
            "^([A-Za-z0-9_.-]+):([A-Za-z0-9_.-]+):([A-Za-z0-9_.+-]+)$");

    private CentralChecker() {
    }

    static List<String> checkPlugin(String groupId, String version, Collection<String> modules, Path pluginPom,
            String repositoryUrl) throws IOException {
        if (version == null || version.endsWith("-SNAPSHOT")) {
            throw new IllegalStateException("Plugin Portal publication requires a release version.");
        }
        SortedSet<String> coordinates = new TreeSet<>();
        for (String module : modules) {
            coordinates.add(groupId + ":" + module + ":" + version);
        }
        Element project = parseProject(pluginPom);
        String pomVersion = directChildText(project, "version");
        if (!version.equals(pomVersion)) {
            throw new IllegalStateException("Plugin POM version " + pomVersion
                    + " differs from effective version " + version + ".");
        }
        Element dependencies = directChild(project, "dependencies");
        if (dependencies != null) {
            NodeList nodes = dependencies.getChildNodes();
            for (int i = 0; i < nodes.getLength(); i++) {
                Node node = nodes.item(i);
                if (node instanceof Element dep && "dependency".equals(localName(dep))) {
                    String depGroup = directChildText(dep, "groupId");
                    String depArtifact = directChildText(dep, "artifactId");
                    String depVersion = directChildText(dep, "version");
                    coordinates.add(depGroup + ":" + depArtifact + ":" + depVersion);
                }
            }
        }
        return checkCoordinates(coordinates, repositoryUrl);
    }

    static List<String> checkCoordinates(Collection<String> coordinates, String repositoryUrl) throws IOException {
        String base = repositoryUrl.endsWith("/")
                ? repositoryUrl.substring(0, repositoryUrl.length() - 1) : repositoryUrl;
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(TIMEOUT)
                .build();
        SortedSet<String> unique = new TreeSet<>(coordinates);
        List<String> results = new ArrayList<>(unique.size());
        for (String coordinate : unique) {
            Matcher matcher = COORDINATE.matcher(coordinate);
            if (!matcher.matches()) {
                throw new IllegalStateException("Cannot resolve an invalid or unresolved Maven coordinate: "
                        + coordinate);
            }
            String groupPath = matcher.group(1).replace('.', '/');
            String artifact = matcher.group(2);
            String artifactVersion = matcher.group(3);
            String url = base + "/" + groupPath + "/" + artifact + "/" + artifactVersion + "/"
                    + artifact + "-" + artifactVersion + ".pom";
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .GET()
                    .timeout(TIMEOUT)
                    .build();
            int status;
            try {
                HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
                status = response.statusCode();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while checking Maven Central URL " + url, e);
            }
            if (status != 200) {
                throw new IllegalStateException("Maven Central dependency unavailable: " + coordinate
                        + " returned HTTP " + status + ". Release it to Central before publishing the plugin. URL: "
                        + url);
            }
            results.add("PASS Maven Central: " + coordinate + " (HTTP 200)");
        }
        return results;
    }

    private static Element parseProject(Path pom) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document document = builder.parse(pom.toFile());
            return document.getDocumentElement();
        } catch (ParserConfigurationException | SAXException e) {
            throw new IllegalStateException("Cannot parse plugin POM " + pom + ": " + e.getMessage(), e);
        }
    }

    private static Element directChild(Element parent, String name) {
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node node = nodes.item(i);
            if (node instanceof Element element && name.equals(localName(element))) {
                return element;
            }
        }
        return null;
    }

    private static String directChildText(Element parent, String name) {
        Element child = directChild(parent, name);
        return child == null ? "" : child.getTextContent().trim();
    }

    private static String localName(Element element) {
        return element.getLocalName() != null ? element.getLocalName() : element.getTagName();
    }
}
