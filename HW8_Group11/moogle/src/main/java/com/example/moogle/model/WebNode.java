package com.example.moogle.model;

import java.util.List;
import java.util.Objects;

public record WebNode(WebPage page, List<WebNode> children) {
    public WebNode {
        Objects.requireNonNull(page, "page");
        children = children == null ? List.of() : List.copyOf(children);
    }
}
