package com.example.moogle.model;

import java.util.List;
import java.util.Objects;

public record WebPage(String url, String title, String bodyText, List<String> links) {
    public WebPage {
        title = Objects.requireNonNullElse(title, "");
        bodyText = Objects.requireNonNullElse(bodyText, "");
        links = links == null ? List.of() : List.copyOf(links);
    }
}
