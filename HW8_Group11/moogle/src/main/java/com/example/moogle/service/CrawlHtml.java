package com.example.moogle.service;

import com.example.moogle.model.WebPage;
import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.*;
import javax.swing.text.html.parser.ParserDelegator;
import java.io.*;
import java.net.URI;
import java.util.ArrayList;

final class CrawlHtml extends HTMLEditorKit.ParserCallback {
    private final URI url;
    private URI base;
    private boolean hasBase, inTitle, inBody, hidden;
    private final StringBuilder title = new StringBuilder(), body = new StringBuilder();
    private final ArrayList<String> links = new ArrayList<>();

    private CrawlHtml(URI url) { this.url = url; this.base = url; }

    static WebPage parse(URI url, String html) throws IOException {
        var parser = new CrawlHtml(url);
        // ParserDelegator's HTML 3.2 grammar otherwise treats body style elements as text.
        String visible = html.replaceAll("(?is)<(style|script)\\b[^>]*>.*?(?:</\\1\\s*>|\\z)", " ");
        new ParserDelegator().parse(new StringReader(visible), parser, true);
        return new WebPage(url.toString(), parser.title.toString().strip(), parser.body.toString().strip(), parser.links);
    }

    @Override
    public void handleStartTag(HTML.Tag tag, MutableAttributeSet attrs, int pos) {
        if (tag == HTML.Tag.TITLE) inTitle = true;
        if (tag == HTML.Tag.BODY) inBody = true;
        if (tag == HTML.Tag.SCRIPT || tag == HTML.Tag.STYLE) hidden = true;
        Object href = attrs.getAttribute(HTML.Attribute.HREF);
        if (tag == HTML.Tag.A && href != null) {
            URI link = CrawlUrls.resolve(base, href.toString().trim());
            if (link != null) links.add(link.toString());
        }
    }

    @Override
    public void handleSimpleTag(HTML.Tag tag, MutableAttributeSet attrs, int pos) {
        if (tag == HTML.Tag.BASE && !hasBase && attrs.getAttribute(HTML.Attribute.HREF) instanceof String href) {
            URI next = CrawlUrls.resolve(url, href.trim());
            if (next != null) { base = next; hasBase = true; }
        }
    }

    @Override
    public void handleEndTag(HTML.Tag tag, int pos) {
        if (tag == HTML.Tag.TITLE) inTitle = false;
        if (tag == HTML.Tag.BODY) inBody = false;
        if (tag == HTML.Tag.SCRIPT || tag == HTML.Tag.STYLE) hidden = false;
    }

    @Override
    public void handleText(char[] text, int pos) {
        if (hidden) return;
        if (inTitle) title.append(text).append(' ');
        else if (inBody) body.append(text).append(' ');
    }
}
