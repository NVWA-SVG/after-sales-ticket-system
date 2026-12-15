package com.xhs.aftersales.controller;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

@Controller
public class PageController {

    private static final String NO_STORE_HEADER = "no-store, no-cache, must-revalidate, max-age=0";

    @GetMapping("/")
    public ResponseEntity<byte[]> userWorkbench() throws IOException {
        return serveStaticHtml("index.html");
    }

    @GetMapping("/approvals")
    public ResponseEntity<byte[]> supervisorWorkbench() throws IOException {
        return serveStaticHtml("approvals.html");
    }

    @GetMapping("/index.html")
    public ResponseEntity<Void> redirectIndex() {
        return redirectNoStore("/");
    }

    @GetMapping("/approvals.html")
    public ResponseEntity<Void> redirectApprovals() {
        return redirectNoStore("/approvals");
    }

    private ResponseEntity<byte[]> serveStaticHtml(String filename) throws IOException {
        byte[] content;
        Path localFile = Path.of("src", "main", "resources", "static", filename);
        if (Files.isRegularFile(localFile)) {
            content = Files.readAllBytes(localFile);
        } else {
            ClassPathResource resource = new ClassPathResource("static/" + filename);
            try (InputStream in = resource.getInputStream()) {
                content = in.readAllBytes();
            }
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
                .header(HttpHeaders.CACHE_CONTROL, NO_STORE_HEADER)
                .header("Pragma", "no-cache")
                .header(HttpHeaders.EXPIRES, "0")
                .body(content);
    }

    private ResponseEntity<Void> redirectNoStore(String location) {
        return ResponseEntity.status(HttpStatus.FOUND)
                .header(HttpHeaders.LOCATION, location)
                .header(HttpHeaders.CACHE_CONTROL, NO_STORE_HEADER)
                .header("Pragma", "no-cache")
                .header(HttpHeaders.EXPIRES, "0")
                .build();
    }
}
